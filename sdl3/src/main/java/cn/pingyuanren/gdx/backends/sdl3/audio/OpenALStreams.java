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

import com.badlogic.gdx.audio.Music;
import com.badlogic.gdx.audio.Sound;
import com.badlogic.gdx.backends.lwjgl3.audio.OpenALLwjgl3Audio;
import com.badlogic.gdx.backends.lwjgl3.audio.OpenALMusic;
import com.badlogic.gdx.backends.lwjgl3.audio.OpenALSound;
import com.badlogic.gdx.utils.GdxRuntimeException;

/**
 * 给 OpenAL 那条路的"字节数组 / 流"入口（包内可见）：数据源、编码的认法和解码器都是和 SDL 那条路共用的，
 * 所以走 OpenAL 也能放内存里的 wav / mp3 / ogg，WAV 认的编码也和老路不一样多（见 {@link WavCodec}）。
 *
 * <p>Music 还是老路的样子：解码在渲染线程每帧的 {@code update()} 里做。</p>
 */
final class OpenALStreams {

    private OpenALStreams() {
    }

    static Music newMusic(OpenALLwjgl3Audio audio, AudioSource source) {
        AudioCodec codec = AudioCodecs.detect(source);
        if (codec == null) {
            throw new GdxRuntimeException("认不出音频格式：" + source.name() + "（认的是 " + AudioCodecs.names() + "）");
        }
        return new StreamMusic(audio, source, codec);
    }

    static Sound newSound(OpenALLwjgl3Audio audio, AudioSource source) {
        AudioCodecs.DecodedPcm decoded = AudioCodecs.decodeAll(source, AudioCodecs.MAX_DECODED_BYTES);
        ByteSound sound = new ByteSound(audio);
        sound.load(decoded.pcm(), decoded.format().channels, decoded.format().bitDepth(), decoded.format().sampleRate);
        return sound;
    }

    static Sound newSoundFromPcm(OpenALLwjgl3Audio audio, short[] pcm, int channels, int sampleRate) {
        byte[] bytes = new byte[pcm.length * 2];
        for (int i = 0; i < pcm.length; i++) {
            bytes[2 * i] = (byte) pcm[i];
            bytes[2 * i + 1] = (byte) (pcm[i] >> 8);
        }
        return newSoundFromPcm(audio, bytes, channels, 16, sampleRate);
    }

    static Sound newSoundFromPcm(OpenALLwjgl3Audio audio, float[] pcm, int channels, int sampleRate) {
        byte[] bytes = new byte[pcm.length * 4];
        for (int i = 0; i < pcm.length; i++) {
            int bits = Float.floatToRawIntBits(pcm[i]);
            bytes[4 * i] = (byte) bits;
            bytes[4 * i + 1] = (byte) (bits >> 8);
            bytes[4 * i + 2] = (byte) (bits >> 16);
            bytes[4 * i + 3] = (byte) (bits >> 24);
        }
        return newSoundFromPcm(audio, bytes, channels, 32, sampleRate);
    }

    private static Sound newSoundFromPcm(OpenALLwjgl3Audio audio, byte[] pcm, int channels, int bitDepth, int sampleRate) {
        ByteSound sound = new ByteSound(audio);
        try {
            sound.load(pcm, channels, bitDepth, sampleRate);
        } catch (GdxRuntimeException e) {
            sound.dispose();
            throw e;
        }
        return sound;
    }

    /** 解码器接在 {@link OpenALMusic} 上。 */
    static final class StreamMusic extends OpenALMusic {
        private final AudioSource source;
        private final AudioCodec codec;
        private final int channels;
        private PcmDecoder decoder;

        StreamMusic(OpenALLwjgl3Audio audio, AudioSource source, AudioCodec codec) {
            super(audio, null);
            this.source = source;
            this.codec = codec;
            // 当场解一下头：格式不对当场报错（老路在 newMusic 的时候就报）
            try (PcmDecoder opened = AudioCodecs.open(source)) {
                PcmFormat format = opened.format();
                channels = format.channels;
                setup(format.channels, format.bitDepth(), format.sampleRate);
            } catch (GdxRuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new GdxRuntimeException("读音频数据出错：" + source.name(), e);
            }
        }

        @Override
        public int read(byte[] buffer) {
            try {
                if (decoder == null) decoder = codec.open(source);
                int n = decoder.read(buffer, 0, buffer.length);
                if (n < 0) {
                    closeDecoder();
                    return -1;
                }
                return n;
            } catch (Exception e) {
                throw new GdxRuntimeException("读音频数据出错：" + source.name(), e);
            }
        }

        @Override
        public void reset() {
            closeDecoder();     // 下一次 read 从头开一路新的
        }

        @Override
        public int getChannels() {
            return channels;
        }

        @Override
        public void dispose() {
            closeDecoder();
            super.dispose();
        }

        private void closeDecoder() {
            if (decoder == null) return;
            try {
                decoder.close();
            } catch (Throwable ignored) {
            }
            decoder = null;
        }
    }

    /** 只是让 {@code setup} 能从外面调。 */
    static final class ByteSound extends OpenALSound {
        ByteSound(OpenALLwjgl3Audio audio) {
            super(audio);
        }

        void load(byte[] pcm, int channels, int bitDepth, int sampleRate) {
            setup(pcm, channels, bitDepth, sampleRate);
        }
    }
}
