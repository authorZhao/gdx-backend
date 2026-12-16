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

package cn.pingyuanren.gdx.backend.demo;

import cn.pingyuanren.gdx.backends.sdl3.audio.AudioCodec;
import cn.pingyuanren.gdx.backends.sdl3.audio.AudioCodecs;
import cn.pingyuanren.gdx.backends.sdl3.audio.AudioSource;
import cn.pingyuanren.gdx.backends.sdl3.audio.PcmDecoder;
import com.badlogic.gdx.utils.GdxRuntimeException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteOrder;

/**
 * 音频自检里不碰设备的那部分：认格式、各种 WAV、mp3、ogg 解出来对不对。顺带是造测试素材的地方
 * （WAV、不出声的 MP3、正弦波）。
 */
final class AudioSelfCheckCodecs {
    /** 测试素材的采样率（比设备的低，验重采样） */
    static final int RATE = 22050;

    private AudioSelfCheckCodecs() {
    }

    static void run(AudioSelfCheck.Check sink) {
        AudioSelfCheckCodecs.sink = sink;
        wavPlain();
        wavConverted();
        wavAdpcmAndOddities();
        detect();
        mp3();
        oggCheck();
        errors();
        streaming();
    }

    private static AudioSelfCheck.Check sink;

    private static void check(String name, boolean good, Object detail) {
        sink.ok(name, good, detail);
    }

    // ------------------------------------------------------------------
    // 素材
    // ------------------------------------------------------------------

    /** 单声道 16 位 WAV，每个采样都是 value（-1..1）。 */
    static byte[] constantMono(float value, float seconds) {
        return wav(1, 1, RATE, 16, 0, null, -1, samples(new float[] {value}, 1, RATE, seconds), -1);
    }

    /** 立体声 16 位 WAV，左边一直是 left、右边一直是 right。 */
    static byte[] constantStereo(float left, float right, float seconds) {
        return wav(1, 2, RATE, 16, 0, null, -1, samples(new float[] {left, right}, 2, RATE, seconds), -1);
    }

    /** 单声道 16 位 WAV，一条正弦波。 */
    static byte[] sineMono(float hz, float amplitude, float seconds, int rate) {
        byte[] data = new byte[(int) (seconds * rate) * 2];
        for (int i = 0; i < data.length / 2; i++) {
            short sample = (short) (Math.sin(2 * Math.PI * hz * i / rate) * amplitude * 32767);
            data[2 * i] = (byte) sample;
            data[2 * i + 1] = (byte) (sample >> 8);
        }
        return wav(1, 1, rate, 16, 0, null, -1, data, -1);
    }

    /** 立体声 16 位 WAV，左边一条正弦波、右边另一条。 */
    static byte[] sineStereo(float leftHz, float rightHz, float amplitude, float seconds, int rate) {
        byte[] data = new byte[(int) (seconds * rate) * 4];
        for (int i = 0; i < data.length / 4; i++) {
            short left = (short) (Math.sin(2 * Math.PI * leftHz * i / rate) * amplitude * 32767);
            short right = (short) (Math.sin(2 * Math.PI * rightHz * i / rate) * amplitude * 32767);
            data[4 * i] = (byte) left;
            data[4 * i + 1] = (byte) (left >> 8);
            data[4 * i + 2] = (byte) right;
            data[4 * i + 3] = (byte) (right >> 8);
        }
        return wav(1, 2, rate, 16, 0, null, -1, data, -1);
    }

    /** 立体声 16 位的小端 PCM（不带 WAV 头），左边一直是 left、右边一直是 right。 */
    static short[] constantStereoPcm(float left, float right, float seconds, int rate) {
        short[] out = new short[(int) (seconds * rate) * 2];
        for (int i = 0; i < out.length; i += 2) {
            out[i] = (short) (left * 32767);
            out[i + 1] = (short) (right * 32767);
        }
        return out;
    }

    /** 单声道 16 位的 PCM（不带 WAV 头），一条正弦波。 */
    static short[] sinePcm(float hz, float amplitude, float seconds, int rate) {
        short[] out = new short[(int) (seconds * rate)];
        for (int i = 0; i < out.length; i++) {
            out[i] = (short) (Math.sin(2 * Math.PI * hz * i / rate) * amplitude * 32767);
        }
        return out;
    }

    /** 立体声 16 位的 PCM（不带 WAV 头），左边一条正弦波、右边另一条。 */
    static short[] sineStereoPcm(float leftHz, float rightHz, float amplitude, float seconds, int rate) {
        short[] out = new short[(int) (seconds * rate) * 2];
        for (int i = 0; i < out.length / 2; i++) {
            out[2 * i] = (short) (Math.sin(2 * Math.PI * leftHz * i / rate) * amplitude * 32767);
            out[2 * i + 1] = (short) (Math.sin(2 * Math.PI * rightHz * i / rate) * amplitude * 32767);
        }
        return out;
    }

    /** 每个采样都是 values 按声道轮着来（交错的 16 位小端 PCM）。 */
    private static byte[] samples(float[] values, int channels, int rate, float seconds) {
        byte[] data = new byte[(int) (seconds * rate) * channels * 2];
        for (int i = 0; i < data.length / 2; i++) {
            short sample = (short) (values[i % channels] * 32767);
            data[2 * i] = (byte) sample;
            data[2 * i + 1] = (byte) (sample >> 8);
        }
        return data;
    }

    /** 一段不出声的 MP3（全是零的帧，解码器照样得认）。 */
    static byte[] silentMp3(boolean stereo, int frames) {
        int side = stereo ? 32 : 17;
        int length = 417;      // MPEG1 Layer III，44100 Hz，128 kbps
        byte[] out = new byte[frames * length];
        for (int f = 0; f < frames; f++) {
            int p = f * length;
            out[p] = (byte) 0xFF;
            out[p + 1] = (byte) 0xFB;
            out[p + 2] = (byte) 0x90;
            out[p + 3] = (byte) (stereo ? 0x00 : 0xC0);
            // 后面全是 0：边信息全零 = 这一帧没有主数据
        }
        return out;
    }

    /** 一段不出声的 MP3，前面带一个空的 ID3v2 标签。 */
    static byte[] silentMp3WithId3() {
        byte[] mp3 = silentMp3(true, 20);
        byte[] out = new byte[mp3.length + 10];
        out[0] = 'I';
        out[1] = 'D';
        out[2] = '3';
        out[3] = 3;
        System.arraycopy(mp3, 0, out, 10, mp3.length);
        return out;
    }

    /** 自检用的 ogg（从 MIT 许可的 SoundFont 里切出来的一个采样）。 */
    static byte[] ogg() {
        try (java.io.InputStream in = AudioSelfCheckCodecs.class.getResourceAsStream("/audio-test/sf3-sample.ogg")) {
            return in == null ? new byte[0] : in.readAllBytes();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
    // ------------------------------------------------------------------
    // WAV
    // ------------------------------------------------------------------

    private static void wavPlain() {
        int n = RATE / 10;     // 0.1 秒
        byte[] ramp = new byte[n * 4];
        for (int i = 0; i < ramp.length; i++) ramp[i] = (byte) (i * 7);
        AudioCodecs.DecodedPcm decoded = decode(wav(1, 2, RATE, 16, 0, null, -1, ramp, -1));
        check("WAV 16 位立体声：认成 16 位、2 声道、22050 Hz",
                decoded.format().channels == 2 && decoded.format().sampleRate == RATE && !decoded.format().floatingPoint,
                decoded.toString());
        check("WAV 16 位立体声：帧数", decoded.frames() == n, decoded.frames() + " 帧，期望 " + n);
        check("WAV 16 位立体声：采样原样交出去", java.util.Arrays.equals(ramp, decoded.pcm()), "和文件里的字节一个一个比");

        byte[] u8 = {0, (byte) 128, (byte) 255};
        float[] f = floats(decode(wav(1, 1, 8000, 8, 0, null, -1, u8, -1)));
        check("WAV 8 位：0 → -1、128 → 0、255 → 0.992",
                f.length == 3 && near(f[0], -1f, 0.001f) && near(f[1], 0, 0.001f) && near(f[2], 32512 / 32768f, 0.001f),
                java.util.Arrays.toString(f));

        byte[] f32 = new byte[n * 2 * 4];
        java.nio.ByteBuffer.wrap(f32).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                .put(new float[] {0.25f, -0.5f});
        for (int i = 2; i < n * 2; i += 2) {
            System.arraycopy(f32, 0, f32, i * 4, 8);
        }
        decoded = decode(wav(3, 2, RATE, 32, 0, null, -1, f32, -1));
        check("WAV 32 位浮点：认成浮点、原样交出去", decoded.format().floatingPoint && java.util.Arrays.equals(f32, decoded.pcm()),
                decoded.toString());
        float[] ff = floats(decoded);
        check("WAV 32 位浮点：数值对", near(ff[0], 0.25f, 1e-6f) && near(ff[1], -0.5f, 1e-6f), ff[0] + " / " + ff[1]);
    }

    private static void wavConverted() {
        // 24 位整数 → 32 位浮点
        byte[] s24 = {1, 0, 0, 0, 0, (byte) 0x80, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF};   // 1、-8388608、-1
        float[] f = floats(decode(wav(1, 1, 8000, 24, 0, null, -1, s24, -1)));
        check("WAV 24 位：1、-8388608、-1（24 位的 -1）→ 浮点",
                f.length == 3 && near(f[0], 1f / 8388608, 1e-9f) && near(f[1], -1f, 1e-6f) && near(f[2], -1f / 8388608, 1e-9f),
                java.util.Arrays.toString(f));
        // 32 位整数 → 32 位浮点
        byte[] s32 = new byte[12];
        java.nio.ByteBuffer.wrap(s32).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                .put(new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE, 65536});
        f = floats(decode(wav(1, 1, 8000, 32, 0, null, -1, s32, -1)));
        check("WAV 32 位整数：最大、最小、65536 → 浮点",
                f.length == 3 && near(f[0], 1f, 1e-6f) && near(f[1], -1f, 1e-6f) && near(f[2], 65536f / 2147483648f, 1e-9f),
                java.util.Arrays.toString(f));
        // 64 位浮点 → 32 位浮点
        byte[] f64 = new byte[16];
        java.nio.ByteBuffer.wrap(f64).order(ByteOrder.LITTLE_ENDIAN).asDoubleBuffer().put(new double[] {-0.75, 0.125});
        f = floats(decode(wav(3, 1, 8000, 64, 0, null, -1, f64, -1)));
        check("WAV 64 位浮点 → 32 位浮点", f.length == 2 && near(f[0], -0.75f, 1e-6f) && near(f[1], 0.125f, 1e-6f),
                java.util.Arrays.toString(f));
        // A-law、mu-law：和 SDL 解出来的对一遍（几个常遇到的码）
        byte[] alaw = {(byte) 0xD5, 0x55, (byte) 0xAA, 0x2A, 0x00};
        f = floats(decode(wav(6, 1, 8000, 8, 0, null, -1, alaw, -1)));
        check("WAV A-law：±8、±32256、-5504",
                f.length == 5 && near(f[0], 8 / 32768f, 1e-6f) && near(f[1], -8 / 32768f, 1e-6f)
                        && near(f[2], 32256 / 32768f, 1e-5f) && near(f[3], -32256 / 32768f, 1e-5f)
                        && near(f[4], -5504 / 32768f, 1e-5f), java.util.Arrays.toString(f));
        byte[] mulaw = {(byte) 0x80, 0x00, (byte) 0xFF, 0x7F, (byte) 0x84};
        f = floats(decode(wav(7, 1, 8000, 8, 0, null, -1, mulaw, -1)));
        check("WAV mu-law：+32124、-32124、0、0、28028",
                f.length == 5 && near(f[0], 32124 / 32768f, 1e-5f) && near(f[1], -32124 / 32768f, 1e-5f) && f[2] == 0 && f[3] == 0
                        && near(f[4], 28028 / 32768f, 1e-5f), java.util.Arrays.toString(f));
        // 可扩展格式：里面包的是 16 位 PCM / 32 位浮点
        byte[] ext = new byte[22];
        ext[0] = 16;
        ext[2] = 3;
        byte[] guid = {1, 0, 0, 0, 0, 0, 16, 0, (byte) 0x80, 0, 0, (byte) 0xAA, 0, 0x38, (byte) 0x9B, 0x71};
        System.arraycopy(guid, 0, ext, 6, 16);
        AudioCodecs.DecodedPcm decoded = decode(wav(0xFFFE, 2, RATE, 16, 0, ext, -1, new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, -1));
        check("WAV 可扩展格式（里面是 16 位 PCM）", !decoded.format().floatingPoint && decoded.frames() == 2, decoded.toString());
        byte[] extF = ext.clone();
        extF[0] = 32;
        byte[] guidF = {3, 0, 0, 0, 0, 0, 16, 0, (byte) 0x80, 0, 0, (byte) 0xAA, 0, 0x38, (byte) 0x9B, 0x71};
        System.arraycopy(guidF, 0, extF, 6, 16);
        decoded = decode(wav(0xFFFE, 1, RATE, 32, 0, extF, -1, new byte[8], -1));
        check("WAV 可扩展格式（里面是 32 位浮点）", decoded.format().floatingPoint && decoded.frames() == 2, decoded.toString());
    }
    private static void wavAdpcmAndOddities() {
        // IMA ADPCM：每块 505 个采样，块对齐 256；交给 SDL 解，解出来是 16 位
        int spb = 505, blocks = 12, align = 256;
        byte[] ima = new byte[blocks * align];
        for (int b = 0; b < blocks; b++) {
            for (int k = 4; k < align; k++) ima[b * align + k] = (byte) (b * 3 + k);
        }
        AudioCodecs.DecodedPcm decoded;
        try {
            decoded = decode(wav(0x11, 1, 8000, 4, align, new byte[] {(byte) spb, 1}, -1, ima, blocks * spb));
        } catch (GdxRuntimeException e) {
            check("WAV IMA ADPCM：交给 SDL 解", false, e.getMessage());
            decoded = null;
        }
        if (decoded != null) {
            check("WAV IMA ADPCM：交给 SDL 解", !decoded.format().floatingPoint && decoded.frames() == blocks * spb, decoded.toString());
            float peak = 0;
            for (float v : floats(decoded)) peak = Math.max(peak, Math.abs(v));
            check("WAV IMA ADPCM：解出来有声", peak > 0.01f, "峰值 " + peak);
        }
        // 数据块的字节数是奇数 / 比文件还长：读到哪儿算哪儿
        decoded = decode(wav(1, 1, 8000, 16, 0, null, -1, new byte[] {1, 2, 3}, -1));
        check("WAV 数据块是奇数字节：只交整帧", decoded.frames() == 1, decoded.toString());
        decoded = decode(wav(1, 1, 8000, 16, 0, null, 100000, new byte[] {1, 2, 3, 4}, -1));
        check("WAV 说的长度比文件长：读到头为止", decoded.frames() == 2, decoded.toString());
        // fmt 前面有个 LIST 块、data 在前 fmt 在后
        byte[] body = samples(new float[] {0.5f}, 1, 8000, 0.01f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "RIFF");
        le(out, 4 + (8 + 4) + (8 + body.length) + (8 + 16), 4);
        write(out, "WAVE");
        write(out, "LIST");
        le(out, 4, 4);
        write(out, "INFO");     // 空的 INFO 列表
        write(out, "data");
        le(out, body.length, 4);
        out.write(body, 0, body.length);
        write(out, "fmt ");
        le(out, 16, 4);
        le(out, 1, 2);
        le(out, 1, 2);
        le(out, 8000, 4);
        le(out, 16000, 4);
        le(out, 2, 2);
        le(out, 16, 2);
        decoded = decode(out.toByteArray());
        check("WAV：fmt 在 data 后面、前面有别的块", decoded.format().sampleRate == 8000 && decoded.frames() == 80
                && near(floats(decoded)[0], 0.5f, 0.001f), decoded.toString());
        // 四声道
        decoded = decode(wav(1, 4, 8000, 16, 0, null, -1, new byte[32], -1));
        check("WAV 四声道：留着四个声道", decoded.format().channels == 4 && decoded.frames() == 4, decoded.toString());
        // 不认的：16 位里写 12 位
        try {
            decode(wav(1, 1, 8000, 12, 0, null, -1, new byte[16], -1));
            check("WAV 12 位 PCM：报错", false, "没报错");
        } catch (GdxRuntimeException e) {
            check("WAV 12 位 PCM：报错", e.getMessage().contains("12"), e.getMessage());
        }
    }

    private static void detect() {
        check("认格式：WAV", name(constantMono(0.5f, 0.05f)).equals("WavCodec"), name(constantMono(0.5f, 0.05f)));
        check("认格式：MP3 帧头", name(silentMp3(true, 3)).equals("Mp3Codec"), name(silentMp3(true, 3)));
        check("认格式：MP3 的 ID3 标签", name(silentMp3WithId3()).equals("Mp3Codec"), name(silentMp3WithId3()));
        check("认格式：Ogg", name(ogg()).equals("OggCodec"), name(ogg()));
        check("认格式：认不出的给 null", AudioCodecs.detect(AudioSource.of(new byte[] {1, 2, 3, 4, 5})) == null, "乱字节");
        // 内容和扩展名不一致：以内容为准
        String named = AudioCodecs.detect(AudioSource.of("名字是骗人的.mp3", constantMono(0.5f, 0.05f))).getClass().getSimpleName();
        check("认格式：内容是 WAV、名字叫 .mp3 → 按 WAV", named.equals("WavCodec"), named);
    }

    private static String name(byte[] data) {
        AudioCodec found = AudioCodecs.detect(AudioSource.of(data));
        return found == null ? "null" : found.getClass().getSimpleName();
    }

    private static void mp3() {
        int frames = 60;
        AudioCodecs.DecodedPcm decoded = decode(silentMp3(true, frames));
        check("MP3：认成 44100 Hz 立体声 16 位", decoded.format().channels == 2 && decoded.format().sampleRate == 44100
                && !decoded.format().floatingPoint, decoded.toString());
        check("MP3：帧数对（每帧 1152 个采样）", decoded.frames() == frames * 1152, decoded.frames() + " 帧，期望 " + frames * 1152);
        check("MP3：第一帧也在（解码器探格式的时候没把它读丢）", decoded.frames() == frames * 1152, "");
        long sum = 0;
        for (byte b : decoded.pcm()) sum |= b;
        check("MP3：全是零的帧解出来是静音", sum == 0, "按位或 = " + sum);
        decoded = decode(silentMp3(false, 30));
        check("MP3：单声道", decoded.format().channels == 1 && decoded.frames() == 30 * 1152, decoded.toString());
        decoded = decode(silentMp3WithId3());
        check("MP3：前面带 ID3 标签", decoded.frames() == 20 * 1152, decoded.toString());
    }

    private static void oggCheck() {
        byte[] data = ogg();
        check("Ogg：素材读到了", data.length > 4000 && data[0] == 'O' && data[1] == 'g' && data[2] == 'g' && data[3] == 'S',
                data.length + " 字节");
        AudioCodecs.DecodedPcm decoded = decode(data);
        float peak = 0;
        for (float v : floats(decoded)) peak = Math.max(peak, Math.abs(v));
        check("Ogg：解出来有声", decoded.frames() > 1000 && peak > 0.05f, decoded + "，峰值 " + peak);
        check("Ogg：素材是单声道的", decoded.format().channels == 1, decoded.toString());
        int whole = decoded.pcm().length;
        // 流式读，块的大小故意不是帧的倍数
        try (PcmDecoder stream = AudioCodecs.open(AudioSource.of(data))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[3333];
            int reads = 0;
            while (true) {
                int n = stream.read(buf, 0, buf.length);
                if (n < 0) break;
                if ((n & 1) != 0) {
                    check("Ogg：流式读交出来的都是整帧", false, "第 " + reads + " 次读了 " + n + " 字节");
                    break;
                }
                out.write(buf, 0, n);
                reads++;
            }
            check("Ogg：流式读下来的和整段解的一样", java.util.Arrays.equals(decoded.pcm(), out.toByteArray()),
                    reads + " 次读，" + out.size() + " / " + whole + " 字节");
            // 定位
            stream.reset();
            stream.read(buf, 0, buf.length);
            int first = stream.read(buf, 0, buf.length);
            boolean seeked = stream.seek(0.5f);
            int after = stream.read(buf, 0, buf.length);
            check("Ogg：能直接定位", seeked && after > 0, "seek 以后读到 " + after + " 字节（重置后第一次读到 " + first + "）");
            stream.reset();
            byte[] again = new byte[4096];
            int have = 0;
            while (have < again.length) {
                int n = stream.read(again, have, again.length - have);
                if (n < 0) break;
                have += n;
            }
            check("Ogg：回到开头以后读的和原来一样", have == 4096 && java.util.Arrays.equals(java.util.Arrays.copyOfRange(decoded.pcm(), 0, 4096),
                    java.util.Arrays.copyOfRange(again, 0, 4096)), "读了 " + have);
        } catch (IOException e) {
            check("Ogg：流式读", false, e.toString());
        }
    }
    private static void errors() {
        expectError("坏数据：乱字节报错", new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, "认不出");
        expectError("坏数据：空的报错", new byte[0], "认不出");
        byte[] garbage = {80, 81, 82, 83, 32, 32, 32, 32, 87, 65, 86, 69, 1, 2, 3};   // RIFF....WAVE 后面是乱的
        try {
            AudioCodecs.decodeAll(AudioSource.of("名字叫.wav", garbage), 1 << 20);
            check("坏数据：名字叫 .wav 的乱字节报 WAV 的错", false, "没报错");
        } catch (GdxRuntimeException e) {
            check("坏数据：名字叫 .wav 的乱字节报 WAV 的错", e.getMessage().contains("WAV"), e.getMessage());
        }
        byte[] wav = constantMono(0.5f, 0.1f);
        expectError("坏数据：截断的 WAV 报错", java.util.Arrays.copyOf(wav, 30), "WAV");
        expectError("坏数据：截断的 MP3 报错", java.util.Arrays.copyOf(silentMp3(true, 3), 200), "MP3");
        expectError("坏数据：顶着 OggS 的乱字节报错", new byte[] {'O', 'g', 'g', 'S', 0, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14},
                "Ogg");
    }

    private static void expectError(String name, byte[] data, String words) {
        try {
            AudioCodecs.decodeAll(AudioSource.of(data), 1 << 20);
            check(name, false, "没报错");
        } catch (GdxRuntimeException e) {
            check(name, e.getMessage().contains(words), e.getMessage());
        }
    }

    private static void streaming() {
        // WAV 流式：块的大小不是帧的倍数；回到开头；定位
        byte[] wav = constantStereo(0.25f, -0.75f, 0.2f);
        AudioCodecs.DecodedPcm whole = decode(wav);
        byte[] expected = whole.pcm();
        try (PcmDecoder stream = AudioCodecs.open(AudioSource.of(wav))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1001];
            int reads = 0;
            boolean wholeFrames = true;
            while (true) {
                int n = stream.read(buf, 7, buf.length - 7);
                if (n < 0) break;
                if ((n & 3) != 0) wholeFrames = false;
                out.write(buf, 7, n);
                reads++;
            }
            check("WAV 流式：块的大小不是帧的倍数，交出来的还是整帧，拼起来和整段解的一样",
                    wholeFrames && java.util.Arrays.equals(expected, out.toByteArray()), reads + " 次读，" + out.size() + " 字节");
            stream.reset();
            byte[] first = new byte[4408];
            int n = stream.read(first, 0, first.length);
            check("WAV 流式：回到开头以后和原来一样", n == 4408 && java.util.Arrays.equals(first, java.util.Arrays.copyOfRange(expected, 0, 4408)),
                    "读了 " + n);
            boolean seeked = stream.seek(0.1f);
            byte[] rest = readAll(stream);
            check("WAV 流式：直接定位到 0.1 秒，后面的和整段解的一样",
                    seeked && java.util.Arrays.equals(rest, java.util.Arrays.copyOfRange(expected, 8820, expected.length)),
                    "seek = " + seeked + "，读到 " + rest.length + " 字节（期望 " + (expected.length - 8820) + "）");
        } catch (IOException e) {
            check("WAV 流式读", false, e.toString());
        }
        // MP3 流式：要换算、要留半帧的那种
        try (PcmDecoder stream = AudioCodecs.open(AudioSource.of(silentMp3(true, 20)))) {
            int total = 0, reads = 0;
            boolean wholeFrames = true;
            byte[] buf = new byte[5000];
            while (true) {
                int n = stream.read(buf, 0, buf.length);
                if (n < 0) break;
                if ((n & 3) != 0) wholeFrames = false;
                total += n;
                reads++;
            }
            check("MP3 流式：读下来的和整段解的一样长、都是整帧",
                    wholeFrames && total == 20 * 1152 * 4, reads + " 次读，" + total + " 字节（期望 " + 20 * 1152 * 4 + "）");
            stream.reset();
            byte[] again = readAll(stream);
            check("MP3 流式：回到开头以后还是一样长", again.length == 20 * 1152 * 4, again.length + " 字节");
            boolean seeked = stream.seek(1f);
            check("MP3 流式：定位是回到开头边解边丢（自己不跳）", !seeked, "seek = " + seeked);
        } catch (IOException e) {
            check("MP3 流式读", false, e.toString());
        }
        // 文件来源：读进内存的（文件没了还能放）和每次重读的（文件没了就报错）
        try {
            java.io.File file = java.io.File.createTempFile("gdx-backend-audio-selfcheck", ".wav");
            file.deleteOnExit();
            java.nio.file.Files.write(file.toPath(), wav);
            com.badlogic.gdx.files.FileHandle handle = new com.badlogic.gdx.files.FileHandle(file);
            AudioSource cached = AudioSource.inMemory(handle);
            AudioSource fresh = AudioSource.of(handle);
            check("文件来源：两种读出来一样",
                    java.util.Arrays.equals(AudioCodecs.decodeAll(cached, 1 << 24).pcm(), AudioCodecs.decodeAll(fresh, 1 << 24).pcm()),
                    file.getName());
            java.nio.file.Files.delete(file.toPath());
            check("文件来源：读进内存的那种，文件删了还能放", AudioCodecs.decodeAll(cached, 1 << 24).frames() == whole.frames(), "");
            try {
                AudioCodecs.decodeAll(fresh, 1 << 24);
                check("文件来源：每次重读的那种，文件没了就报错", false, "没报错");
            } catch (GdxRuntimeException e) {
                check("文件来源：每次重读的那种，文件没了就报错", true, "报了");
            }
        } catch (IOException e) {
            check("文件来源", false, e.toString());
        }
        // 一次性的流：读一次进内存，之后可以反复来
        byte[] data = constantMono(0.5f, 0.05f);
        AudioSource once = AudioSource.of(new java.io.ByteArrayInputStream(data));
        int a = AudioCodecs.decodeAll(once, 1 << 20).frames();
        int b = AudioCodecs.decodeAll(once, 1 << 20).frames();
        check("流来源：第一次读进去，第二次还能从头来", a == b && a > 0, a + " / " + b + " 帧");
    }

    private static byte[] readAll(PcmDecoder stream) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        while (true) {
            int n = stream.read(buf, 0, buf.length);
            if (n < 0) break;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    static AudioCodecs.DecodedPcm decode(byte[] data) {
        return AudioCodecs.decodeAll(AudioSource.of(data), AudioCodecs.MAX_DECODED_BYTES);
    }

    /** 解出来的 PCM 换成每个采样的浮点数（-1..1，交错的）。 */
    static float[] floats(AudioCodecs.DecodedPcm decoded) {
        byte[] pcm = decoded.pcm();
        if (decoded.format().floatingPoint) {
            float[] out = new float[pcm.length / 4];
            java.nio.ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out);
            return out;
        }
        float[] out = new float[pcm.length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (short) ((pcm[2 * i] & 0xFF) | pcm[2 * i + 1] << 8) * (1f / 32768f);
        }
        return out;
    }

    static boolean near(float a, float b, float tolerance) {
        return Math.abs(a - b) <= tolerance;
    }

    /**
     * 拼一个 WAV。blockAlign 传 0 就按 bits * channels / 8 算；dataSize 传 -1 就按 data.length；
     * factSamples 传 -1 不写 fact 块。
     */
    static byte[] wav(int tag, int channels, int rate, int bits, int blockAlign, byte[] extraFmt, int dataSize, byte[] data,
                      int factSamples) {
        int align = blockAlign != 0 ? blockAlign : Math.max(1, bits * channels / 8);
        int extra = extraFmt == null ? 0 : 2 + extraFmt.length;
        int size = dataSize >= 0 ? dataSize : data.length;
        boolean fact = tag != 1 && tag != 3 && tag != 0xFFFE;
        int fmtSize = 16 + extra;
        int riffSize = 4 + (8 + fmtSize) + (fact ? 12 : 0) + 8 + size + (size & 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "RIFF");
        le(out, riffSize, 4);
        write(out, "WAVE");
        write(out, "fmt ");
        le(out, fmtSize, 4);
        le(out, tag, 2);
        le(out, channels, 2);
        le(out, rate, 4);
        le(out, rate * align, 4);
        le(out, align, 2);
        le(out, bits, 2);
        if (extraFmt != null) {
            le(out, extraFmt.length, 2);
            out.write(extraFmt, 0, extraFmt.length);
        }
        if (fact) {
            write(out, "fact");
            le(out, 4, 4);
            le(out, Math.max(0, factSamples), 4);
        }
        write(out, "data");
        le(out, size, 4);
        out.write(data, 0, Math.min(data.length, size));
        if ((size & 1) != 0 && size <= data.length) out.write(0);
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, String four) {
        for (int i = 0; i < four.length(); i++) out.write(four.charAt(i));
    }

    private static void le(ByteArrayOutputStream out, int value, int bytes) {
        for (int i = 0; i < bytes; i++) out.write((value >>> (8 * i)) & 0xFF);
    }
}
