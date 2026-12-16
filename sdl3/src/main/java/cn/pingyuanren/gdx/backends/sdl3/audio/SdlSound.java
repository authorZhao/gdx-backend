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

import com.badlogic.gdx.audio.Sound;

/**
 * libGDX 的 {@link Sound}（短音效，整段解码留在内存里，可以同时放好几路），走 {@link SfxBus}。
 *
 * <p>用法、返回值和 OpenAL 那边的 {@code OpenALSound} 一样：{@code play} 给一个编号，拿编号停、暂停、改音量 / 音调 / 声像 / 循环；
 * 同时放的路数有上限（{@code audioDeviceSimultaneousSources}，缺省 16），满了把最早开始的那一路让出来。</p>
 */
public class SdlSound implements Sound {
    private final SdlAudio audio;
    /** 交错存放的采样，已经是 -1..1 的浮点：单声道每帧一个，立体声每帧两个 */
    final float[] samples;
    final int channels;
    final int sampleRate;
    final int frames;
    private volatile boolean disposed;

    /** 从解出来的 PCM 建。超过两个声道的并成立体声。 */
    SdlSound(SdlAudio audio, AudioCodecs.DecodedPcm decoded) {
        this.audio = audio;
        PcmFormat format = decoded.format();
        this.sampleRate = format.sampleRate;
        byte[] pcm = decoded.pcm();
        int source = format.channels;
        int frameBytes = format.frameSize();
        int count = pcm.length / frameBytes;
        this.channels = source == 1 ? 1 : 2;
        this.frames = count;
        float[] out = new float[count * channels];
        boolean floating = format.floatingPoint;
        for (int i = 0; i < count; i++) {
            if (source > 2) {
                // 多声道并成两个：偶数声道归左，奇数声道归右，各取平均
                float left = 0, right = 0;
                int lefts = 0, rights = 0;
                for (int c = 0; c < source; c++) {
                    float value = sample(pcm, i, c, frameBytes, floating);
                    if ((c & 1) == 0) {
                        left += value;
                        lefts++;
                    } else {
                        right += value;
                        rights++;
                    }
                }
                out[i * 2] = left / lefts;
                out[i * 2 + 1] = right / rights;
            } else {
                for (int c = 0; c < channels; c++) {
                    out[i * channels + c] = sample(pcm, i, c, frameBytes, floating);
                }
            }
        }
        this.samples = out;
    }

    /** 直接给现成的 PCM。 */
    SdlSound(SdlAudio audio, float[] samples, int channels, int sampleRate) {
        this.audio = audio;
        this.samples = samples;
        this.channels = channels;
        this.sampleRate = sampleRate;
        this.frames = samples.length / channels;
    }

    private static float sample(byte[] pcm, int frame, int channel, int frameBytes, boolean floating) {
        int p = frame * frameBytes;
        if (floating) {
            p += channel * 4;
            return Float.intBitsToFloat((pcm[p] & 0xFF) | (pcm[p + 1] & 0xFF) << 8 | (pcm[p + 2] & 0xFF) << 16 | pcm[p + 3] << 24);
        }
        p += channel * 2;
        return (short) ((pcm[p] & 0xFF) | pcm[p + 1] << 8) * (1f / 32768f);
    }

    @Override
    public long play() {
        return play(1);
    }

    @Override
    public long play(float volume) {
        return start(false, volume, 1, 0);
    }

    @Override
    public long play(float volume, float pitch, float pan) {
        return start(false, volume, pitch, pan);
    }

    @Override
    public long loop() {
        return loop(1);
    }

    @Override
    public long loop(float volume) {
        return start(true, volume, 1, 0);
    }

    @Override
    public long loop(float volume, float pitch, float pan) {
        return start(true, volume, pitch, pan);
    }

    private long start(boolean looping, float volume, float pitch, float pan) {
        if (disposed) return 0;
        return audio.bus().add(this, looping, volume, pitch, pan);
    }

    @Override
    public void stop() {
        audio.bus().stopAll(this);
    }

    @Override
    public void pause() {
        audio.bus().setPausedAll(this, true);
    }

    @Override
    public void resume() {
        audio.bus().setPausedAll(this, false);
    }

    @Override
    public void stop(long soundId) {
        audio.bus().stop(soundId);
    }

    @Override
    public void pause(long soundId) {
        SfxBus.Voice voice = audio.bus().find(soundId);
        if (voice != null) voice.paused = true;
    }

    @Override
    public void resume(long soundId) {
        SfxBus.Voice voice = audio.bus().find(soundId);
        if (voice != null) {
            voice.paused = false;
            audio.bus().poke();
        }
    }

    @Override
    public void setLooping(long soundId, boolean looping) {
        SfxBus.Voice voice = audio.bus().find(soundId);
        if (voice != null) voice.looping = looping;
    }

    /** @param pitch 播放速度，也是音调：1 = 原样，2 = 高一个八度。小于等于 0 的不管（和老路一样）。 */
    @Override
    public void setPitch(long soundId, float pitch) {
        if (pitch <= 0) return;
        SfxBus.Voice voice = audio.bus().find(soundId);
        if (voice != null) voice.pitch = pitch;
    }

    @Override
    public void setVolume(long soundId, float volume) {
        SfxBus.Voice voice = audio.bus().find(soundId);
        if (voice != null) voice.volume = volume;
    }

    @Override
    public void setPan(long soundId, float pan, float volume) {
        SfxBus.Voice voice = audio.bus().find(soundId);
        if (voice != null) {
            voice.pan = Math.max(-1f, Math.min(1f, pan));
            voice.volume = volume;
        }
    }

    @Override
    public void dispose() {
        if (disposed) return;
        disposed = true;
        audio.bus().forget(this);
    }

    /** 一共多长（秒）。 */
    public float duration() {
        return frames / (float) sampleRate;
    }

    /** 采样率。 */
    public int getRate() {
        return sampleRate;
    }

    /** 声道数。 */
    public int getChannels() {
        return channels;
    }
}
