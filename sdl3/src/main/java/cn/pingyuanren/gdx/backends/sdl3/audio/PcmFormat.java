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
 * 解码出来的 PCM 长什么样：各个声道交错存放、小端；每个采样是 16 位有符号整数或者 32 位浮点。
 *
 * <p>不可变。</p>
 */
public final class PcmFormat {

    /** 声道数（1 = 单声道，2 = 立体声） */
    public final int channels;
    /** 采样率（Hz） */
    public final int sampleRate;
    /** true = 每个采样 32 位浮点；false = 16 位有符号整数 */
    public final boolean floatingPoint;

    public PcmFormat(int channels, int sampleRate, boolean floatingPoint) {
        if (channels < 1 || channels > 8) {
            throw new IllegalArgumentException("声道数只能是 1 到 8：" + channels);
        }
        if (sampleRate < 1000 || sampleRate > 768000) {
            throw new IllegalArgumentException("采样率不对：" + sampleRate);
        }
        this.channels = channels;
        this.sampleRate = sampleRate;
        this.floatingPoint = floatingPoint;
    }

    /** 一帧（每个声道各一个采样）的字节数 */
    public int frameSize() {
        return channels * (floatingPoint ? 4 : 2);
    }

    /** 每秒的字节数 */
    public int bytesPerSecond() {
        return sampleRate * frameSize();
    }

    /** 这么多秒对应的字节数（取整帧） */
    public int bytes(float seconds) {
        long frames = (long) (seconds * sampleRate);
        return (int) Math.min(Integer.MAX_VALUE, frames * frameSize());
    }

    /** 这么多字节是多长时间（秒） */
    public float seconds(long bytes) {
        return (float) bytes / bytesPerSecond();
    }

    /** 每个采样的位数（16 或 32） */
    public int bitDepth() {
        return floatingPoint ? 32 : 16;
    }

    /** SDL 的采样格式（{@code SDL_AUDIO_S16LE} / {@code SDL_AUDIO_F32LE}） */
    public int sdlFormat() {
        return floatingPoint ? 0x8120 : 0x8010;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof PcmFormat)) return false;
        PcmFormat other = (PcmFormat) obj;
        return channels == other.channels && sampleRate == other.sampleRate && floatingPoint == other.floatingPoint;
    }

    @Override
    public int hashCode() {
        return (channels * 31 + sampleRate) * 31 + (floatingPoint ? 1 : 0);
    }

    @Override
    public String toString() {
        return channels + " 声道 " + sampleRate + " Hz " + bitDepth() + " 位" + (floatingPoint ? "浮点" : "");
    }
}
