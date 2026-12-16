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

import com.badlogic.gdx.audio.AudioRecorder;
import com.badlogic.gdx.utils.GdxRuntimeException;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDL_AudioSpec;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_DEVICE_DEFAULT_RECORDING;
import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_S16LE;
import static org.lwjgl.sdl.SDLAudio.SDL_DestroyAudioStream;
import static org.lwjgl.sdl.SDLAudio.SDL_GetAudioStreamData;
import static org.lwjgl.sdl.SDLAudio.SDL_OpenAudioDeviceStream;
import static org.lwjgl.sdl.SDLAudio.SDL_ResumeAudioStreamDevice;
import static org.lwjgl.sdl.SDLTimer.SDL_DelayNS;

/**
 * libGDX 的 {@link AudioRecorder}：SDL 的录音设备，16 位。
 *
 * <p>不走 Java Sound 了（老路的 {@code JavaSoundAudioRecorder} 在 java.desktop 里）。设备没了以后
 * {@code read} 读出来的全是 0，不抛异常。</p>
 */
public class SdlAudioRecorder implements AudioRecorder {
    private final Object guard = new Object();
    private long stream;
    /** 原生内存的中转 */
    private ByteBuffer bytes;
    private ShortBuffer samples;

    public SdlAudioRecorder(int samplingRate, boolean isMono) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_AudioSpec want = SDL_AudioSpec.malloc(stack).set(SDL_AUDIO_S16LE, isMono ? 1 : 2, samplingRate);
            stream = SDL_OpenAudioDeviceStream(SDL_AUDIO_DEVICE_DEFAULT_RECORDING, want, null, 0);
            if (stream == 0) {
                throw new GdxRuntimeException("打不开录音设备：" + SDLError.SDL_GetError());
            }
            SDL_ResumeAudioStreamDevice(stream);
        }
        bytes = MemoryUtil.memAlloc(8192).order(ByteOrder.LITTLE_ENDIAN);
        samples = bytes.asShortBuffer();
    }

    @Override
    public void read(short[] out, int offset, int numSamples) {
        int count = Math.min(numSamples, out.length - offset);
        if (count <= 0) return;
        synchronized (guard) {
            if (stream == 0) {
                java.util.Arrays.fill(out, offset, offset + count, (short) 0);
                return;
            }
            int done = 0;
            while (done < count) {
                int wanted = Math.min(count - done, bytes.capacity() / 2);
                bytes.clear();
                bytes.limit(wanted * 2);
                int got = SDL_GetAudioStreamData(stream, bytes);
                if (got < 0) break;             // 设备没了
                if (got == 0) {
                    SDL_DelayNS(1_000_000L);   // 还没录到：绑在录音设备上的流正常会等着给，这儿是兜底
                    continue;
                }
                int have = got / 2;
                samples.position(0);
                samples.limit(have);
                samples.get(out, offset + done, have);
                done += have;
            }
        }
    }

    @Override
    public void dispose() {
        long mine;
        ByteBuffer buffer;
        synchronized (guard) {
            mine = stream;
            stream = 0;
            buffer = bytes;
            bytes = null;
            samples = null;
        }
        if (mine != 0) SDL_DestroyAudioStream(mine);     // 它开的那台逻辑设备跟着关
        if (buffer != null) MemoryUtil.memFree(buffer);
    }
}
