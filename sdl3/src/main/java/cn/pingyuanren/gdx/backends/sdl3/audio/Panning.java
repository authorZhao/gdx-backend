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

/**
 * 左右声像（pan，-1 = 全在左，0 = 居中，1 = 全在右）换算成增益。包内可见。
 *
 * <p>SDL 的流只有一路音量，没有左右，所以声像是这儿算出来、喂数据的时候乘上去的。</p>
 * <ul>
 *   <li>单声道：左 = cos((pan + 1) π / 4)，右 = sin((pan + 1) π / 4)。等功率：居中的时候两边各 0.707，和 OpenAL 的缺省一样。
 *       一个采样没法同时去两只耳朵乘两个数，所以单声道的流是扩成立体声再交给 SDL 的；</li>
 *   <li>立体声：往左偏的时候右声道的采样往左边挪，往右偏的时候反过来；pan = -1 时左右两个声道叠到左耳，右耳没声。
 *       pan = 0 是原样，所以不用乘。</li>
 * </ul>
 */
final class Panning {

    private Panning() {
    }

    /** 单声道的一个采样去左右耳各乘多少：{@code out[0]} = 左，{@code out[1]} = 右。 */
    static void mono(float pan, float[] out) {
        float angle = (Math.max(-1f, Math.min(1f, pan)) + 1f) * (float) Math.PI / 4f;
        out[0] = (float) Math.cos(angle);
        out[1] = (float) Math.sin(angle);
    }

    /**
     * 立体声的四个增益，写到 {@code out}：{@code [左声道→左耳, 右声道→左耳, 左声道→右耳, 右声道→右耳]}。
     * pan = 0 的时候是 {@code {1, 0, 0, 1}}。
     */
    static void stereo(float pan, float[] out) {
        pan = Math.max(-1f, Math.min(1f, pan));
        float t = Math.abs(pan) * (float) Math.PI / 2f;
        float own = (float) Math.cos(t);      // 偏离的那一侧，自己这一路剩多少
        float cross = (float) Math.sin(t);    // 挪到另一侧去多少
        if (pan <= 0) {
            out[0] = 1f;
            out[1] = cross;
            out[2] = 0f;
            out[3] = own;
        } else {
            out[0] = own;
            out[1] = 0f;
            out[2] = cross;
            out[3] = 1f;
        }
    }

    /**
     * 单声道的 PCM 扩成立体声：每个采样左边一份、右边一份。
     *
     * @param srcBytes {@code src} 里有多少字节（单声道的，整帧）
     * @return 写到 {@code dst} 里多少字节（{@code srcBytes} 的两倍）
     */
    static int expandMono(byte[] src, int srcOff, int srcBytes, byte[] dst, PcmFormat format, float left, float right) {
        if (format.floatingPoint) {
            int samples = srcBytes / 4;
            for (int i = 0; i < samples; i++) {
                float sample = Float.intBitsToFloat(loadInt(src, srcOff + i * 4));
                storeInt(dst, i * 8, Float.floatToRawIntBits(sample * left));
                storeInt(dst, i * 8 + 4, Float.floatToRawIntBits(sample * right));
            }
        } else {
            int samples = srcBytes / 2;
            for (int i = 0; i < samples; i++) {
                short sample = loadShort(src, srcOff + i * 2);
                storeShort(dst, i * 4, (short) (sample * left));
                storeShort(dst, i * 4 + 2, (short) (sample * right));
            }
        }
        return srcBytes * 2;
    }

    /** 就地给一段立体声的 PCM 乘上声像增益（整帧的字节数）。 */
    static void applyStereo(byte[] pcm, int off, int bytes, boolean floating, float pan) {
        float[] gains = new float[4];
        stereo(pan, gains);
        int end = off + bytes;
        if (floating) {
            for (int p = off; p < end; p += 8) {
                float leftSample = Float.intBitsToFloat(loadInt(pcm, p));
                float rightSample = Float.intBitsToFloat(loadInt(pcm, p + 4));
                storeInt(pcm, p, Float.floatToRawIntBits(leftSample * gains[0] + rightSample * gains[1]));
                storeInt(pcm, p + 4, Float.floatToRawIntBits(leftSample * gains[2] + rightSample * gains[3]));
            }
        } else {
            for (int p = off; p < end; p += 4) {
                short leftSample = loadShort(pcm, p);
                short rightSample = loadShort(pcm, p + 2);
                storeShort(pcm, p, (short) (leftSample * gains[0] + rightSample * gains[1]));
                storeShort(pcm, p + 2, (short) (leftSample * gains[2] + rightSample * gains[3]));
            }
        }
    }

    private static int loadInt(byte[] b, int p) {
        return (b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8 | (b[p + 2] & 0xFF) << 16 | b[p + 3] << 24;
    }

    private static void storeInt(byte[] b, int p, int value) {
        b[p] = (byte) value;
        b[p + 1] = (byte) (value >> 8);
        b[p + 2] = (byte) (value >> 16);
        b[p + 3] = (byte) (value >> 24);
    }

    private static short loadShort(byte[] b, int p) {
        return (short) ((b[p] & 0xFF) | b[p + 1] << 8);
    }

    private static void storeShort(byte[] b, int p, short value) {
        b[p] = (byte) value;
        b[p + 1] = (byte) (value >> 8);
    }
}
