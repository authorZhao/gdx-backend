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

import java.io.IOException;
import java.io.InputStream;

/**
 * WAV。
 *
 * <p>RIFF 自己解析，采样数据边读边交出去，不整份解码，所以拿它做 Music 也不占内存；16 位 PCM 和 32 位浮点原样交出去
 * （一个采样都不动）。认这些编码：</p>
 * <ul>
 *   <li>PCM 8 / 16 / 24 / 32 位、IEEE 浮点 32 / 64 位（24 / 32 位和浮点交出去的是 32 位浮点，其余是 16 位整数）；</li>
 *   <li>A-law、mu-law 8 位；</li>
 *   <li>IMA ADPCM、MS ADPCM：这两种没法流着解，整份交给 SDL 的 {@code SDL_LoadWAV_IO} 解了留在内存里；</li>
 *   <li>WAVE_FORMAT_EXTENSIBLE：看它里面包的是哪种。</li>
 * </ul>
 *
 * <p>老路（libGDX 原来的 Wav 类）只认 8 / 16 位 PCM 和 32 / 64 位浮点，别的直接报"WAV files must be PCM"。</p>
 */
public final class WavCodec implements AudioCodec {

    private static final int TAG_PCM = 0x0001;
    private static final int TAG_MS_ADPCM = 0x0002;
    private static final int TAG_FLOAT = 0x0003;
    private static final int TAG_ALAW = 0x0006;
    private static final int TAG_MULAW = 0x0007;
    private static final int TAG_IMA_ADPCM = 0x0011;
    private static final int TAG_EXTENSIBLE = 0xFFFE;

    @Override
    public boolean detect(byte[] head, int length, String hint) {
        if (length >= 12) {
            boolean riff = ascii(head, 0, "RIFF") || ascii(head, 0, "RF64");
            if (riff) return ascii(head, 8, "WAVE");
        }
        return "wav".equals(hint);
    }

    @Override
    public PcmDecoder open(AudioSource source) throws Exception {
        WavInfo info;
        try (InputStream in = source.open()) {
            info = WavInfo.read(in, source.name());
        }
        if (info.tag == TAG_IMA_ADPCM || info.tag == TAG_MS_ADPCM) {
            return NativeWav.decode(source);
        }
        return new Decoder(source, info);
    }

    static boolean ascii(byte[] bytes, int offset, String text) {
        if (offset + text.length() > bytes.length) return false;
        for (int i = 0; i < text.length(); i++) {
            if (bytes[offset + i] != text.charAt(i)) return false;
        }
        return true;
    }

    static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8;
    }

    static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | (b[off + 1] & 0xFFL) << 8 | (b[off + 2] & 0xFFL) << 16 | (b[off + 3] & 0xFFL) << 24;
    }

    /** 读满 n 个字节或者到头；返回读到的字节数。 */
    static int readFully(InputStream in, byte[] b, int off, int n) throws IOException {
        int got = 0;
        while (got < n) {
            int r = in.read(b, off + got, n - got);
            if (r < 0) break;
            got += r;
        }
        return got;
    }

    /** 跳过 n 个字节（真读过去，流不一定支持 seek）。 */
    static void skipFully(InputStream in, long n) throws IOException {
        while (n > 0) {
            long skipped = in.skip(n);
            if (skipped > 0) {
                n -= skipped;
            } else {
                if (in.read() < 0) throw new IOException("文件比它自己说的短");
                n--;
            }
        }
    }

    /** fmt 和 data 两个块里要用的东西。 */
    static final class WavInfo {
        int tag;
        int channels;
        int sampleRate;
        int bitsPerSample;
        int blockAlign;
        /** 采样数据在流里的起始位置 */
        long dataOffset = -1;
        /** 采样数据的字节数；负数 = 不知道，读到头为止 */
        long dataLength = -1;
        /** read() 回来的时候流是不是正好停在数据开头 */
        boolean positioned = true;

        static WavInfo read(InputStream in, String name) throws IOException {
            byte[] h = new byte[12];
            readFully(in, h, 0, h.length);
            if (!ascii(h, 0, "RIFF") && !ascii(h, 0, "RF64")) {
                throw new GdxRuntimeException("不是 WAV（开头不是 RIFF）：" + name);
            }
            if (!ascii(h, 8, "WAVE")) {
                throw new GdxRuntimeException("不是 WAV（RIFF 里面不是 WAVE）：" + name);
            }
            WavInfo info = new WavInfo();
            long pos = 12;
            byte[] ch = new byte[8];
            while (true) {
                if (readFully(in, ch, 0, ch.length) < ch.length) break;
                long size = u32(ch, 4);
                long body = pos + 8;
                long padded = size + (size & 1);
                if (ascii(ch, 0, "fmt ")) {
                    if (size < 16) throw new GdxRuntimeException("WAV 的 fmt 块太短：" + name);
                    byte[] fmt = new byte[(int) Math.min(size, 64)];
                    readFully(in, fmt, 0, fmt.length);
                    info.tag = u16(fmt, 0);
                    info.channels = u16(fmt, 2);
                    info.sampleRate = (int) u32(fmt, 4);
                    info.blockAlign = u16(fmt, 12);
                    info.bitsPerSample = u16(fmt, 14);
                    if (info.tag == TAG_EXTENSIBLE && size >= 40) {
                        // 可扩展格式：真正是哪种写在 SubFormat 这个 GUID 的头两个字节里
                        info.tag = u16(fmt, 24);
                        int validBits = u16(fmt, 18);
                        if (validBits != 0) info.bitsPerSample = validBits;
                    }
                    skipFully(in, size - fmt.length);
                } else if (ascii(ch, 0, "data")) {
                    info.dataOffset = body;
                    info.dataLength = size == 0 || size > Integer.MAX_VALUE ? -1 : size;
                    if (info.sampleRate != 0) break;
                    // fmt 还没出现（少见）：位置记下了，先把数据跳过去接着找
                    info.positioned = false;
                    skipFully(in, padded);
                } else {
                    skipFully(in, padded);
                }
                pos = body + padded;
            }
            if (info.dataOffset < 0) throw new GdxRuntimeException("WAV 里没有数据块（data）：" + name);
            if (info.sampleRate == 0) throw new GdxRuntimeException("WAV 里没有格式块（fmt ）：" + name);
            return info;
        }
    }
    /** mu-law → 16 位线性（下标是文件里的那个字节） */
    private static final short[] MULAW = new short[256];
    /** A-law → 16 位线性 */
    private static final short[] ALAW = new short[256];

    static {
        // 两张表照 ITU G.711 常见的反变换（Sun 的 g711.c 那一份）；和 SDL 解出来的同一个算法
        for (int i = 0; i < 256; i++) {
            int u = ~i & 0xFF;               // mu-law 是按位取反存的
            int t = ((u & 0x0F) << 3) + 0x84;
            t <<= (u & 0x70) >> 4;
            MULAW[i] = (short) ((u & 0x80) != 0 ? 0x84 - t : t - 0x84);
            int a = i ^ 0x55;
            t = (a & 0x0F) << 4;
            int seg = (a & 0x70) >> 4;
            if (seg == 0) {
                t += 8;
            } else {
                t += 0x108;
                if (seg > 1) t <<= seg - 1;
            }
            ALAW[i] = (short) ((a & 0x80) != 0 ? t : -t);
        }
    }

    private static GdxRuntimeException bad(String name, String why) {
        return new GdxRuntimeException("WAV 放不了（" + name + "）：" + why);
    }

    /** 解出来该是什么样；这种编码放不了就报错。 */
    static PcmFormat outputFormat(WavInfo info, String name) {
        int bits = info.bitsPerSample;
        boolean floating;
        switch (info.tag) {
            case TAG_PCM:
                floating = bits == 24 || bits == 32;
                if (!floating && bits != 8 && bits != 16) throw bad(name, "PCM 只认 8 / 16 / 24 / 32 位，这个是 " + bits + " 位");
                break;
            case TAG_FLOAT:
                floating = true;
                if (bits != 32 && bits != 64) throw bad(name, "浮点只认 32 / 64 位，这个是 " + bits + " 位");
                break;
            case TAG_ALAW:
            case TAG_MULAW:
                floating = false;
                if (bits != 8) throw bad(name, "A-law / mu-law 只有 8 位的，这个是 " + bits + " 位");
                break;
            default:
                throw bad(name, "不支持的编码（格式标记 " + Integer.toHexString(info.tag) + "）");
        }
        try {
            return new PcmFormat(info.channels, info.sampleRate, floating);
        } catch (IllegalArgumentException e) {
            throw bad(name, e.getMessage());
        }
    }

    /** PCM 和 A-law / mu-law：边读边交。 */
    private static final class Decoder implements PcmDecoder {
        private final AudioSource source;
        private final String name;
        private final int tag;
        private final int sourceBits;
        /** 文件里的字节就是交出去的样子（16 位 PCM、32 位浮点） */
        private final boolean direct;
        private final PcmFormat format;
        /** 文件里一帧多少字节 */
        private int inFrame;
        private InputStream in;
        /** 数据块里还剩多少字节；负数 = 读到头为止 */
        private long remaining;
        /** 要换算时的中转 */
        private byte[] raw;

        Decoder(AudioSource source, WavInfo info) throws Exception {
            this.source = source;
            this.name = source.name();
            this.tag = info.tag;
            this.sourceBits = info.bitsPerSample;
            this.inFrame = Math.max(1, info.channels * (info.bitsPerSample >> 3));
            this.format = outputFormat(info, name);
            this.direct = (info.tag == TAG_PCM && info.bitsPerSample == 16) || (info.tag == TAG_FLOAT && info.bitsPerSample == 32);
            start();
        }

        private void start() throws IOException {
            close();
            InputStream input = openSource();
            WavInfo info;
            try {
                info = WavInfo.read(input, name);
            } catch (Exception e) {
                closeQuietly(input);
                throw e;
            }
            if (info.tag != tag || info.channels != format.channels || info.sampleRate != format.sampleRate) {
                closeQuietly(input);
                throw bad(name, "重新打开以后格式变了");
            }
            if (!info.positioned) {
                // 数据块在格式块前面：找格式的时候把数据跳过去了，重新开一条挪到数据开头
                closeQuietly(input);
                input = openSource();
                try {
                    skipFully(input, info.dataOffset);
                } catch (IOException e) {
                    closeQuietly(input);
                    throw e;
                }
            }
            inFrame = Math.max(1, info.channels * (info.bitsPerSample >> 3));
            remaining = info.dataLength;
            in = input;
        }

        private InputStream openSource() throws IOException {
            try {
                return source.open();
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(name + "：打不开", e);
            }
        }

        @Override
        public PcmFormat format() {
            return format;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            InputStream input = in;
            if (input == null) return -1;
            int frame = format.frameSize();
            int frames = len / frame;
            if (remaining >= 0) frames = (int) Math.min(frames, remaining / inFrame);
            if (frames <= 0) return -1;
            int need = frames * inFrame;
            int got;
            // 16 位 PCM 和 32 位浮点的字节原样交；32 位整数虽然也是一帧 4 个字节，得换算
            if (direct) {
                // 16 位 PCM、32 位浮点：原样交出去
                got = readFully(input, buf, off, need);
            } else {
                if (raw == null || raw.length < need) raw = new byte[need];
                got = readFully(input, raw, 0, need);
            }
            if (got <= 0) return -1;
            if (remaining >= 0) remaining -= got;
            int have = got / inFrame;
            if (have == 0) return -1;
            if (!direct) convert(raw, buf, off, have);
            return have * frame;
        }

        /** raw 里的 have 帧（文件里的样子）换算成 16 位整数 / 32 位浮点，写到 buf[off]。 */
        private void convert(byte[] raw, byte[] buf, int off, int have) {
            int samples = have * format.channels;
            int p = 0, q = off;
            switch (tag) {
                case TAG_PCM:
                    if (!format.floatingPoint) {
                        // 8 位无符号 → 16 位有符号
                        for (int i = 0; i < samples; i++, q += 2) {
                            int v = ((raw[p++] & 0xFF) - 128) << 8;
                            buf[q] = (byte) v;
                            buf[q + 1] = (byte) (v >> 8);
                        }
                    } else if (sourceBits == 24) {
                        for (int i = 0; i < samples; i++, q += 4) {
                            int v = (raw[p] & 0xFF) | (raw[p + 1] & 0xFF) << 8 | raw[p + 2] << 16;
                            p += 3;
                            putFloat(buf, q, v * (1f / 8388608f));
                        }
                    } else {
                        for (int i = 0; i < samples; i++, q += 4) {
                            int v = (int) u32(raw, p);
                            p += 4;
                            putFloat(buf, q, v * (1f / 2147483648f));
                        }
                    }
                    break;
                case TAG_FLOAT:
                    for (int i = 0; i < samples; i++, q += 4) {
                        long bits = (long) u32(raw, p) | u32(raw, p + 4) << 32;
                        p += 8;
                        putFloat(buf, q, (float) Double.longBitsToDouble(bits));
                    }
                    break;
                case TAG_ALAW:
                    for (int i = 0; i < samples; i++, q += 2) {
                        int v = ALAW[raw[p++] & 0xFF];
                        buf[q] = (byte) v;
                        buf[q + 1] = (byte) (v >> 8);
                    }
                    break;
                default:
                    for (int i = 0; i < samples; i++, q += 2) {
                        int v = MULAW[raw[p++] & 0xFF];
                        buf[q] = (byte) v;
                        buf[q + 1] = (byte) (v >> 8);
                    }
            }
        }

        @Override
        public void reset() throws IOException {
            start();
        }

        @Override
        public boolean seek(float seconds) throws IOException {
            start();
            long bytes = format.bytes(seconds) / format.frameSize() * inFrame;
            if (remaining >= 0) bytes = Math.min(bytes, remaining);
            try {
                skipFully(in, bytes);
            } catch (IOException e) {
                throw bad(name, "定位的时候读不到数据");
            }
            if (remaining >= 0) remaining -= bytes;
            return true;
        }

        @Override
        public void close() {
            closeQuietly(in);
            in = null;
        }
    }

    private static void putFloat(byte[] buf, int off, float value) {
        int bits = Float.floatToRawIntBits(value);
        buf[off] = (byte) bits;
        buf[off + 1] = (byte) (bits >> 8);
        buf[off + 2] = (byte) (bits >> 16);
        buf[off + 3] = (byte) (bits >> 24);
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) return;
        try {
            in.close();
        } catch (IOException ignored) {
        }
    }
    /** 已经整份解好的 PCM，留在内存里（ADPCM 那两种）。 */
    static final class MemoryDecoder implements PcmDecoder {
        private final PcmFormat format;
        private final byte[] pcm;
        private int position;

        MemoryDecoder(PcmFormat format, byte[] pcm) {
            this.format = format;
            this.pcm = pcm;
        }

        @Override
        public PcmFormat format() {
            return format;
        }

        @Override
        public int read(byte[] buf, int off, int len) {
            int frame = format.frameSize();
            int n = Math.min(len, pcm.length - position);
            n -= n % frame;
            if (n <= 0) return -1;
            System.arraycopy(pcm, position, buf, off, n);
            position += n;
            return n;
        }

        @Override
        public void reset() {
            position = 0;
        }

        @Override
        public boolean seek(float seconds) {
            position = (int) Math.min(pcm.length, format.bytes(seconds));
            return true;
        }

        @Override
        public void close() {
        }
    }
}
