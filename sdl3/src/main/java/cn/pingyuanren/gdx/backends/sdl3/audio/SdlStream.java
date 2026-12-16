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
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDL_AudioSpec;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

import static org.lwjgl.sdl.SDLAudio.SDL_BindAudioStream;
import static org.lwjgl.sdl.SDLAudio.SDL_ClearAudioStream;
import static org.lwjgl.sdl.SDLAudio.SDL_CreateAudioStream;
import static org.lwjgl.sdl.SDLAudio.SDL_DestroyAudioStream;
import static org.lwjgl.sdl.SDLAudio.SDL_FlushAudioStream;
import static org.lwjgl.sdl.SDLAudio.SDL_GetAudioStreamQueued;
import static org.lwjgl.sdl.SDLAudio.SDL_PutAudioStreamData;
import static org.lwjgl.sdl.SDLAudio.SDL_SetAudioStreamGain;
import static org.lwjgl.sdl.SDLAudio.SDL_UnbindAudioStream;

/**
 * 一条 SDL 音频流（包内可见）：一种格式的 PCM 从这头进，SDL 负责换成设备要的采样率和格式，交给设备，和别的流混在一起。
 *
 * <p>几件实测的事（SDL 3.4.14）：</p>
 * <ul>
 *   <li>{@code SDL_PutAudioStreamData} <b>不挡</b>：灌多少进多少，队列想多大就多大。所以要自己看着
 *       {@link #queued()} 掌握节奏，不然整首歌一下全排进去了，停不掉、延迟也大；</li>
 *   <li>从设备上解绑（{@code SDL_UnbindAudioStream}）以后排队的数据还在，再绑上去接着放——暂停就这么做
 *       （{@code SDL_PauseAudioStreamDevice} 暂停的是整个逻辑设备，所有流一起停，不能用）；</li>
 *   <li>数据到头的时候最后几个采样压在重采样器里出不来，要 {@link #flush()} 一下；</li>
 *   <li>流销毁了指针就没了：别的线程正调着 SDL 的时候销毁会崩。所以每个调用和 {@link #destroy()} 都在同一把锁上。</li>
 * </ul>
 */
final class SdlStream {

    private final Object guard = new Object();
    private final SdlOutput output;
    private final long stream;
    private final PcmFormat format;
    private boolean bound;
    /** 调用方要的暂停（解绑了，排队的音频留着） */
    private boolean paused;
    private boolean destroyed;
    /** byte[] → 原生内存的中转 */
    private ByteBuffer scratch;

    private SdlStream(SdlOutput output, long stream, PcmFormat format) {
        this.output = output;
        this.stream = stream;
        this.format = format;
    }

    /** 建一条、绑到设备上。 */
    static SdlStream create(SdlOutput output, PcmFormat format) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_AudioSpec src = SDL_AudioSpec.malloc(stack).set(format.sdlFormat(), format.channels, format.sampleRate);
            long handle = SDL_CreateAudioStream(src, null);
            if (handle == 0) throw new GdxRuntimeException("SDL_CreateAudioStream 失败：" + SDLError.SDL_GetError());
            SdlStream created = new SdlStream(output, handle, format);
            created.bound = SDL_BindAudioStream(output.deviceId(), handle);
            output.register(created);
            return created;
        }
    }

    PcmFormat format() {
        return format;
    }

    /** 还有多少字节没被设备取走（按输入格式算） */
    int queued() {
        synchronized (guard) {
            return destroyed ? 0 : SDL_GetAudioStreamQueued(stream);
        }
    }

    /** 排着队的音频还有多少毫秒 */
    float queuedMillis() {
        return format.seconds(queued()) * 1000f;
    }

    /** 交出去；{@code bytes} 的 position 到 limit 必须是整帧。 */
    void put(ByteBuffer bytes) {
        if (!bytes.hasRemaining()) return;
        synchronized (guard) {
            if (!destroyed) SDL_PutAudioStreamData(stream, bytes);
        }
    }

    /** 拷到原生内存再交出去（SDL 只认指针）。 */
    void put(byte[] bytes, int offset, int length) {
        if (length <= 0) return;
        synchronized (guard) {
            if (destroyed) return;
            if (scratch == null || scratch.capacity() < length) {
                if (scratch != null) MemoryUtil.memFree(scratch);
                scratch = MemoryUtil.memAlloc(length);
            }
            scratch.clear();
            scratch.put(bytes, offset, length);
            scratch.flip();
            SDL_PutAudioStreamData(stream, scratch);
        }
    }

    /** 这一路的音量（0 到 1；SDL 交出去之前乘上） */
    void setGain(float gain) {
        synchronized (guard) {
            if (!destroyed) SDL_SetAudioStreamGain(stream, gain);
        }
    }

    /** 暂停 = 从设备上解下来（排队的不丢，也不出声）；继续 = 再绑上去。 */
    void setPaused(boolean value) {
        synchronized (guard) {
            paused = value;
            bindIfNeeded();
        }
    }

    boolean isPaused() {
        synchronized (guard) {
            return paused;
        }
    }

    /** 设备换了一个：绑着的（没要求暂停的）挪到新设备上，排队的不丢。 */
    void rebind() {
        synchronized (guard) {
            bound = false;
            bindIfNeeded();
        }
    }

    private void bindIfNeeded() {
        if (destroyed) return;
        if (paused) {
            if (bound) SDL_UnbindAudioStream(stream);
            bound = false;
        } else {
            int device = output.deviceId();
            if (device != 0 && !bound) bound = SDL_BindAudioStream(device, stream);
        }
    }

    /** 排队的全丢掉（剩下的那一个设备缓冲照旧放完）。 */
    void clear() {
        synchronized (guard) {
            if (!destroyed) SDL_ClearAudioStream(stream);
        }
    }

    /** 数据到这儿完了：重采样器里压着的最后几个采样放出来。 */
    void flush() {
        synchronized (guard) {
            if (!destroyed) SDL_FlushAudioStream(stream);
        }
    }

    void destroy() {
        synchronized (guard) {
            if (destroyed) return;
            destroyed = true;     // 先立标志：等在锁上的调用进来以后什么都不做
            SDL_DestroyAudioStream(stream);
            if (scratch != null) {
                MemoryUtil.memFree(scratch);
                scratch = null;
            }
        }
        output.unregister(this);   // 锁外做：SdlOutput 那边的锁和这儿的锁不能对着拿
    }
}
