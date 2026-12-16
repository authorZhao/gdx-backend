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
import org.lwjgl.PointerBuffer;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLIOStream;
import org.lwjgl.sdl.SDL_AudioSpec;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_F32LE;
import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_FRAMESIZE;
import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_S16LE;
import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_S8;
import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_S32LE;
import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_U8;
import static org.lwjgl.sdl.SDLAudio.SDL_LoadWAV_IO;
import static org.lwjgl.sdl.SDLStdinc.nSDL_free;

/**
 * 整份交给 SDL 自己的 WAV 加载器（{@code SDL_LoadWAV_IO}）。
 *
 * <p>IMA ADPCM、MS ADPCM 只有它会解，所以 {@link WavCodec} 碰到这两种就转到这儿。它不需要先起 SDL 的音频子系统。
 * 解出来的采样格式：PCM 8 位 → U8、16 位 → S16、24 / 32 位 → S32、浮点 32 位 → F32、A-law / mu-law / ADPCM → S16。
 * 这儿统一成 16 位整数或者 32 位浮点（{@link PcmFormat} 只认这两种）。</p>
 */
final class NativeWav {

    private NativeWav() {
    }

    /** 把数据源整份读进来再解。 */
    static WavCodec.MemoryDecoder decode(AudioSource source) throws Exception {
        byte[] data = AudioSources.readAll(source);
        if (data.length == 0) throw new GdxRuntimeException("WAV 是空的：" + source.name());
        ByteBuffer memory = MemoryUtil.memAlloc(data.length);
        try {
            memory.put(data);
            memory.flip();
            return decode(memory, source.name());
        } finally {
            MemoryUtil.memFree(memory);
        }
    }

    /** {@code data} 的 position 到 limit 之间是一份完整的 WAV。 */
    static WavCodec.MemoryDecoder decode(ByteBuffer data, String name) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long io = SDLIOStream.SDL_IOFromConstMem(data);
            SDL_AudioSpec spec = SDL_AudioSpec.calloc(stack);
            PointerBuffer buffer = stack.mallocPointer(1);
            IntBuffer length = stack.mallocInt(1);
            SDLError.SDL_ClearError();
            if (!SDL_LoadWAV_IO(io, true, spec, buffer, length)) {
                throw new GdxRuntimeException("SDL_LoadWAV_IO 打不开 " + name + "：" + SDLError.SDL_GetError());
            }
            long address = buffer.get(0);
            try {
                return convert(spec, address, length.get(0), name);
            } finally {
                // 是 SDL 自己分配的，得用 SDL_free 放
                nSDL_free(address);
            }
        }
    }

    private static WavCodec.MemoryDecoder convert(SDL_AudioSpec spec, long address, int bytes, String name) {
        int frame = SDL_AUDIO_FRAMESIZE(spec);
        int channels = spec.channels();
        int rate = spec.freq();
        if (frame <= 0 || channels < 1 || channels > 8 || rate < 1000 || rate > 768000 || bytes <= 0) {
            throw new GdxRuntimeException("WAV 放不了（" + name + "）：SDL 读出来的格式不对（" + spec.channels() + " 声道 "
                    + spec.freq() + " Hz，每帧 " + frame + " 字节，共 " + bytes + " 字节）");
        }
        int frames = bytes / frame;
        int samples = frames * channels;
        ByteBuffer pcm = MemoryUtil.memByteBuffer(address, bytes).order(ByteOrder.LITTLE_ENDIAN);
        try {
            switch (spec.format()) {
                case SDL_AUDIO_S16LE:
                case SDL_AUDIO_F32LE: {
                    byte[] out = new byte[frames * frame];
                    pcm.get(out);
                    return new WavCodec.MemoryDecoder(new PcmFormat(channels, rate, spec.format() == SDL_AUDIO_F32LE), out);
                }
                case SDL_AUDIO_S32LE: {
                    // 32 位整数 → 32 位浮点
                    byte[] out = new byte[samples * 4];
                    for (int i = 0; i < samples; i++) {
                        int bits = Float.floatToRawIntBits(pcm.getInt() * (1f / 2147483648f));
                        out[i * 4] = (byte) bits;
                        out[i * 4 + 1] = (byte) (bits >> 8);
                        out[i * 4 + 2] = (byte) (bits >> 16);
                        out[i * 4 + 3] = (byte) (bits >> 24);
                    }
                    return new WavCodec.MemoryDecoder(new PcmFormat(channels, rate, true), out);
                }
                case SDL_AUDIO_U8:
                case SDL_AUDIO_S8: {
                    // 8 位 → 16 位
                    byte[] out = new byte[samples * 2];
                    boolean signed = spec.format() == SDL_AUDIO_S8;
                    for (int i = 0; i < samples; i++) {
                        int v = pcm.get();
                        v = (signed ? v : v + 128) << 8;
                        out[i * 2] = (byte) v;
                        out[i * 2 + 1] = (byte) (v >> 8);
                    }
                    return new WavCodec.MemoryDecoder(new PcmFormat(channels, rate, false), out);
                }
                default:
                    throw new GdxRuntimeException("WAV 放不了（" + name + "）：SDL 读出来的是没见过的采样格式 "
                            + Integer.toHexString(spec.format()));
            }
        } catch (IllegalArgumentException e) {
            throw new GdxRuntimeException("WAV 放不了（" + name + "）：" + e.getMessage(), e);
        }
    }
}
