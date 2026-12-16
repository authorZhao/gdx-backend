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

import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.GdxRuntimeException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * 编码的登记处：哪几种、怎么认、怎么开、怎么整段解。两套输出（OpenAL、SDL）都从这儿拿 PCM。
 *
 * <p>自带 {@link WavCodec}、{@link Mp3Codec}、{@link OggCodec}；要加别的 {@link #register(AudioCodec)}（后加的先问）。</p>
 *
 * <pre>{@code
 * AudioCodecs.DecodedPcm pcm = AudioCodecs.decodeAll(AudioSource.of(bytes), AudioCodecs.MAX_DECODED_BYTES);
 * float seconds = pcm.format().seconds(pcm.pcm().length);
 * }</pre>
 */
public final class AudioCodecs {

    /** 认格式看开头多少字节 */
    public static final int HEAD = 16;
    /** 整段解码的缺省上限：再长的当流放 */
    public static final int MAX_DECODED_BYTES = 64 << 20;

    private static final Array<AudioCodec> codecs = new Array<>(AudioCodec.class);

    static {
        codecs.add(new WavCodec());
        codecs.add(new Mp3Codec());
        codecs.add(new OggCodec());
    }

    private AudioCodecs() {
    }

    /** 登记一种编码。后登记的先问。 */
    public static void register(AudioCodec codec) {
        synchronized (codecs) {
            codecs.insert(0, codec);
        }
    }

    /** 认出来的编码的名字，用 " / " 隔开。 */
    public static String names() {
        synchronized (codecs) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < codecs.size; i++) {
                if (i > 0) sb.append(" / ");
                sb.append(codecs.items[i].getClass().getSimpleName());
            }
            return sb.toString();
        }
    }

    /** 这份数据是哪种编码；认不出返回 null。 */
    public static AudioCodec detect(AudioSource source) {
        byte[] head = new byte[HEAD];
        int length;
        try (InputStream in = source.open()) {
            length = readHead(in, head);
        } catch (Exception e) {
            throw new GdxRuntimeException("读不了音频数据：" + source.name(), e);
        }
        String hint = extension(source.name());
        synchronized (codecs) {
            for (int i = 0; i < codecs.size; i++) {
                AudioCodec codec = codecs.items[i];
                if (codec.detect(head, length, hint)) return codec;
            }
        }
        return null;
    }

    /** 认格式并开一路解码（从头开始）。认不出、数据坏了，抛 GdxRuntimeException。 */
    public static PcmDecoder open(AudioSource source) {
        AudioCodec codec = detect(source);
        if (codec == null) {
            throw new GdxRuntimeException("认不出音频格式：" + source.name() + "（认的是 " + names() + "）");
        }
        try {
            return codec.open(source);
        } catch (GdxRuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new GdxRuntimeException("读音频数据出错：" + source.name(), e);
        }
    }

    /** 整段解成 PCM。解出来超过 maxBytes 字节抛异常。 */
    public static DecodedPcm decodeAll(AudioSource source, int maxBytes) {
        try (PcmDecoder decoder = open(source)) {
            PcmFormat format = decoder.format();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[Math.max(4096, format.frameSize() * 1024)];
            int idle = 0;
            while (true) {
                int n = decoder.read(buf, 0, buf.length);
                if (n < 0) break;
                if (n == 0) {
                    // 解码器不该一直给 0；真碰上了别在这儿转到天荒地老
                    if (++idle > 64) throw new IOException("解码器不出数据");
                    continue;
                }
                idle = 0;
                if (out.size() > maxBytes - n) {
                    throw new GdxRuntimeException("音频太长了，解出来超过 " + maxBytes + " 字节：" + source.name());
                }
                out.write(buf, 0, n);
            }
            return new DecodedPcm(format, out.toByteArray());
        } catch (IOException e) {
            throw new GdxRuntimeException("读音频数据出错：" + source.name(), e);
        }
    }

    private static int readHead(InputStream in, byte[] head) throws IOException {
        int got = 0;
        while (got < head.length) {
            int n = in.read(head, got, head.length - got);
            if (n < 0) break;
            got += n;
        }
        return got;
    }

    /** 名字里的扩展名（小写）；没有就是 null。 */
    static String extension(String name) {
        if (name == null) return null;
        int dot = name.lastIndexOf('.'), slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (dot <= slash || dot == name.length() - 1 || name.length() - dot > 6) return null;
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 整段解出来的 PCM：交错、小端，16 位整数或者 32 位浮点（看 {@link #format()}）。 */
    public static final class DecodedPcm {
        private final PcmFormat format;
        private final byte[] pcm;

        DecodedPcm(PcmFormat format, byte[] pcm) {
            this.format = format;
            this.pcm = pcm;
        }

        public PcmFormat format() {
            return format;
        }

        public byte[] pcm() {
            return pcm;
        }

        /** 多少帧。 */
        public int frames() {
            return pcm.length / format.frameSize();
        }

        @Override
        public String toString() {
            return format + "，" + frames() + " 帧，" + format.seconds(pcm.length) + " 秒";
        }
    }
}
