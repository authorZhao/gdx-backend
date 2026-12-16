/*
 * gdx-backend — libGDX 桌面后端集合（SDL3）
 * Copyright (c) 2026 gdx-backend contributors
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Project home: https://github.com/authorZhao/gdx-backend
 */

package cn.pingyuanren.gdx.backends.sdl3.audio;

import com.badlogic.gdx.utils.GdxRuntimeException;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.MP3Decoder;
import javazoom.jl.decoder.OutputBuffer;

import java.io.IOException;
import java.io.InputStream;

/**
 * MP3：JLayer（libGDX 改过的那份，和 OpenAL 那条路是同一个解码器）边放边解。
 *
 * <p>mp3 没法直接跳到某处，所以 {@link PcmDecoder#seek} 不管用：定位的时候是"回到开头、边解边丢"。</p>
 */
public final class Mp3Codec implements AudioCodec {

    @Override
    public boolean detect(byte[] head, int length, String hint) {
        if (length >= 3 && WavCodec.ascii(head, 0, "ID3")) return true;
        // 没有标签的开头直接就是一帧：11 位同步字全是 1
        if (length >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xE0) == 0xE0) return true;
        return "mp3".equals(hint);
    }

    @Override
    public PcmDecoder open(AudioSource source) throws Exception {
        return new Decoder(source);
    }

    private static final class Decoder implements PcmDecoder {
        private final AudioSource source;
        private final String name;
        private PcmFormat format;
        private InputStream in;
        private Bitstream bitstream;
        private MP3Decoder decoder;
        private OutputBuffer output;
        /** 上一帧没交完的部分（解码器的缓冲下一帧要重用，得拷出来） */
        private byte[] pending;
        private int pendingPos;
        private int pendingEnd;

        Decoder(AudioSource source) throws Exception {
            this.source = source;
            this.name = source.name();
            reopen();
        }

        private void reopen() {
            close();
            pending = null;
            pendingPos = pendingEnd = 0;
            InputStream input;
            try {
                input = source.open();
            } catch (Exception e) {
                throw new GdxRuntimeException("MP3 打不开：" + name, e);
            }
            Bitstream bits = new Bitstream(input);
            MP3Decoder fresh = new MP3Decoder();     // 解码器不能跨流重用：换一条流就得换一个（libGDX 也这样）
            try {
                Header header;
                try {
                    header = bits.readFrame();
                } catch (BitstreamException e) {
                    throw new GdxRuntimeException("MP3 打不开：" + name, e);
                }
                if (header == null) throw new GdxRuntimeException("MP3 里一帧都没有：" + name);
                int channels = header.mode() == Header.SINGLE_CHANNEL ? 1 : 2;
                PcmFormat found;
                try {
                    found = new PcmFormat(channels, header.getSampleRate(), false);
                } catch (IllegalArgumentException e) {
                    throw new GdxRuntimeException("MP3 放不了（" + name + "）：" + e.getMessage(), e);
                }
                OutputBuffer out = new OutputBuffer(channels, false);
                fresh.setOutputBuffer(out);
                try {
                    bits.unreadFrame();     // 探格式读掉的那一帧退回去：第一帧不能丢
                } catch (BitstreamException e) {
                    throw new GdxRuntimeException("MP3 打不开：" + name, e);
                }
                if (format != null && !format.equals(found)) {
                    throw new GdxRuntimeException("MP3 重新打开以后格式变了：" + name);
                }
                format = found;
                in = input;
                bitstream = bits;
                decoder = fresh;
                output = out;
            } catch (Throwable t) {
                closeBitstream(bits);
                closeQuietly(input);
                throw t;
            }
        }

        @Override
        public PcmFormat format() {
            return format;
        }

        @Override
        public int read(byte[] buf, int off, int len) {
            Bitstream bits = bitstream;
            if (bits == null) return -1;
            int frameSize = format.frameSize();
            int wanted = len - len % frameSize;
            int total = 0;
            if (pendingPos < pendingEnd) {
                int n = Math.min(wanted, pendingEnd - pendingPos);
                System.arraycopy(pending, pendingPos, buf, off, n);
                pendingPos += n;
                total = n;
            }
            while (total < wanted) {
                Header header;
                try {
                    header = bits.readFrame();
                } catch (BitstreamException e) {
                    throw new GdxRuntimeException("读 MP3 出错：" + name, e);
                }
                if (header == null) break;     // 到头了
                try {
                    decoder.decodeFrame(header, bits);
                } catch (Exception ignored) {
                    // JLayer 碰到坏帧偶尔抛数组越界；整帧丢掉接着来（libGDX 也这么兜的）
                }
                bits.closeFrame();
                int n = output.reset();
                int room = (wanted - total) / frameSize * frameSize;
                int take = Math.min(n, room);
                System.arraycopy(output.getBuffer(), 0, buf, off + total, take);
                total += take;
                if (take < n) {
                    // 这一帧没交完，剩下的拷走
                    int rest = n - take;
                    if (pending == null || pending.length < rest) pending = new byte[rest];
                    System.arraycopy(output.getBuffer(), take, pending, 0, rest);
                    pendingPos = 0;
                    pendingEnd = rest;
                    break;
                }
            }
            return total > 0 ? total : -1;
        }

        @Override
        public void reset() {
            reopen();
        }

        @Override
        public void close() {
            closeBitstream(bitstream);
            bitstream = null;
            decoder = null;
            output = null;
            closeQuietly(in);
            in = null;
        }

        private static void closeBitstream(Bitstream bits) {
            if (bits == null) return;
            try {
                bits.close();
            } catch (BitstreamException ignored) {
            }
        }

        private static void closeQuietly(InputStream in) {
            if (in == null) return;
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
    }
}
