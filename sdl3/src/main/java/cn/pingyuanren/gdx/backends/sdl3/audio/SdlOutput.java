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

import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDL_AudioSpec;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK;
import static org.lwjgl.sdl.SDLAudio.SDL_AUDIO_F32LE;
import static org.lwjgl.sdl.SDLAudio.SDL_CloseAudioDevice;
import static org.lwjgl.sdl.SDLAudio.SDL_GetAudioDeviceFormat;
import static org.lwjgl.sdl.SDLAudio.SDL_GetCurrentAudioDriver;
import static org.lwjgl.sdl.SDLAudio.SDL_GetAudioDeviceName;
import static org.lwjgl.sdl.SDLAudio.SDL_GetAudioPlaybackDevices;
import static org.lwjgl.sdl.SDLAudio.SDL_OpenAudioDevice;
import static org.lwjgl.sdl.SDLInit.SDL_INIT_AUDIO;
import static org.lwjgl.sdl.SDLInit.SDL_InitSubSystem;
import static org.lwjgl.sdl.SDLInit.SDL_QuitSubSystem;
import static org.lwjgl.sdl.SDLStdinc.nSDL_free;

/**
 * 输出那头（包内可见）：SDL 的音频子系统、一个逻辑设备、挂在它上面的所有流。
 *
 * <p>整个后端就开这一个逻辑设备，设备格式是「32 位浮点、立体声、输出设备自己的采样率」：每条流从自己的格式一步换成
 * 设备要的，所有流由 SDL 混在一起。混音用浮点是留余量：几路叠起来超过满刻度也不在中间被削。</p>
 *
 * <p>设备到第一次出声才开。开着默认设备的逻辑设备，拔了耳机、系统换了默认设备，SDL 自己会挪过去。</p>
 *
 * <p>锁：这儿的 {@code lock} 和每条流自己的锁不能嵌着拿（{@code SdlStream.setPaused} 拿着流的锁的时候会来读设备编号），
 * 所以设备编号、采样率这几个数是 volatile 的，读不加锁。</p>
 */
final class SdlOutput {

    private static final int WORK_CHANNELS = 2;
    private static final int DEFAULT_RATE = 48000;

    private final Object lock = new Object();
    /** 逻辑设备的编号；0 = 还没开 */
    private volatile int device;
    /** 混音的采样率 */
    private volatile int rate = DEFAULT_RATE;
    /** 设备一回取多少帧（最后一个缓冲在设备里还要播这么久） */
    private volatile int sampleFrames = 512;
    /** SDL 实际在用的音频驱动 */
    private volatile String driver;
    /** 指定的输出设备名；null = 跟着系统缺省 */
    private String deviceName;
    private boolean subsystemUp;
    /** 起不来（没有声卡、驱动加载失败）：之后所有声音都不出声 */
    private boolean dead;
    private boolean closed;
    private final List<SdlStream> streams = new ArrayList<>();

    /** 没有输出设备可用（起不来，或者已经关了）。 */
    boolean isDead() {
        synchronized (lock) {
            return dead || closed;
        }
    }

    /**
     * 起音频子系统、开逻辑设备。已经开着就直接用。
     *
     * @return 现在有设备可用
     */
    boolean ensureDevice() {
        synchronized (lock) {
            if (closed) return false;
            if (device != 0) return true;
            if (dead) return false;
            if (!subsystemUp) {
                if (!SDL_InitSubSystem(SDL_INIT_AUDIO)) {
                    dead = true;
                    return false;
                }
                subsystemUp = true;
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int opened = openLogical(stack);
                if (opened == 0) {
                    dead = true;
                    return false;
                }
                device = opened;
                driver = SDL_GetCurrentAudioDriver();
                SDL_AudioSpec got = SDL_AudioSpec.calloc(stack);
                IntBuffer frames = stack.mallocInt(1);
                if (SDL_GetAudioDeviceFormat(opened, got, frames) && frames.get(0) > 0) {
                    sampleFrames = frames.get(0);
                }
            }
            return true;
        }
    }

    /** SDL 实际在用的音频驱动（"wasapi"、"dummy"、"disk"……）；还没开是 null。 */
    String driver() {
        return driver;
    }

    /** 逻辑设备的编号；还没开是 0。 */
    int deviceId() {
        return device;
    }

    /** 只起音频子系统（列设备、录音、SDL_LoadWAV 之外的那些要用）。起不来返回 false。 */
    boolean ensureSubsystem() {
        synchronized (lock) {
            if (closed) return false;
            if (!subsystemUp) {
                if (!SDL_InitSubSystem(SDL_INIT_AUDIO)) return false;
                subsystemUp = true;
            }
            return true;
        }
    }

    /** 混音的采样率（{@link #ensureDevice} 之后才有数）。 */
    int rate() {
        return rate;
    }

    /** 设备里正在播的那一个缓冲有多长（毫秒）。 */
    float bufferMillis() {
        return sampleFrames * 1000f / rate;
    }

    /** 建一条流、绑到设备上。没有设备返回 null。 */
    SdlStream createStream(PcmFormat format) {
        if (!ensureDevice()) return null;
        synchronized (lock) {
            if (closed || device == 0) return null;
            return SdlStream.create(this, format);
        }
    }

    void register(SdlStream stream) {
        synchronized (lock) {
            streams.add(stream);
        }
    }

    void unregister(SdlStream stream) {
        synchronized (lock) {
            streams.remove(stream);
        }
    }

    /** 输出设备的名字。 */
    String[] devices() {
        synchronized (lock) {
            if (dead || closed) return new String[0];
            if (!subsystemUp) {
                if (!SDL_InitSubSystem(SDL_INIT_AUDIO)) return new String[0];
                subsystemUp = true;
            }
            IntBuffer ids = SDL_GetAudioPlaybackDevices();
            if (ids == null) return new String[0];
            try {
                String[] names = new String[ids.remaining()];
                for (int i = 0; i < names.length; i++) {
                    String name = SDL_GetAudioDeviceName(ids.get(i));
                    names[i] = name == null ? ("设备 " + ids.get(i)) : name;
                }
                return names;
            } finally {
                nSDL_free(MemoryUtil.memAddress(ids));
            }
        }
    }

    /**
     * 换输出设备。绑着的流挪到新设备上，排队的音频不丢。
     *
     * @param name {@link #devices()} 里的一个名字；null 或者空的 = 回到系统缺省
     * @return 换成功了（设备还没开的时候也算成功：下次开的时候按新名字）
     */
    boolean switchDevice(String name) {
        synchronized (lock) {
            deviceName = name == null || name.isBlank() ? null : name;
            if (closed) return false;
            if (device == 0 || dead) return true;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int opened = openLogical(stack);
                if (opened == 0) return false;
                int old = device;
                device = opened;
                for (SdlStream stream : new ArrayList<>(streams)) stream.rebind();
                SDL_CloseAudioDevice(old);
            }
            return true;
        }
    }
    /** 全关：流、设备、音频子系统。 */
    void close() {
        List<SdlStream> remaining;
        synchronized (lock) {
            closed = true;
            remaining = new ArrayList<>(streams);
            streams.clear();
        }
        for (SdlStream stream : remaining) stream.destroy();     // 锁外做：destroy 要拿流自己的锁
        synchronized (lock) {
            if (device != 0) {
                SDL_CloseAudioDevice(device);
                device = 0;
            }
            if (subsystemUp) {
                SDL_QuitSubSystem(SDL_INIT_AUDIO);
                subsystemUp = false;
            }
        }
    }

    /** 按现在的设置开一个逻辑设备；开不出来返回 0。 */
    private int openLogical(MemoryStack stack) {
        int physical = SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK;
        if (deviceName != null) {
            physical = findDevice(stack, deviceName);
            if (physical == 0) deviceName = null;      // 这个设备没了：退回系统缺省
        }
        SDL_AudioSpec want = SDL_AudioSpec.malloc(stack).set(SDL_AUDIO_F32LE, WORK_CHANNELS, 0);
        SDL_AudioSpec nativeFormat = SDL_AudioSpec.calloc(stack);
        IntBuffer frames = stack.mallocInt(1);
        // 采样率取设备自己的，设备这头就不用再重采样了。spec 里 freq 写 0 拿到的是 SDL 的缺省值 44100，不是设备的，所以得先问
        rate = SDL_GetAudioDeviceFormat(physical, nativeFormat, frames) && nativeFormat.freq() > 0
                ? nativeFormat.freq() : DEFAULT_RATE;
        want.freq(rate);
        int opened = SDL_OpenAudioDevice(physical, want);
        if (opened == 0) {
            SDLError.SDL_GetError();
            if (physical != SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK) {
                // 指定的设备开不出来（被独占、坏了）：退回系统缺省
                deviceName = null;
                opened = SDL_OpenAudioDevice(SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK, want);
            }
        }
        return opened;
    }

    /** 按名字找设备的编号；找不到返回 0。 */
    private static int findDevice(MemoryStack stack, String name) {
        IntBuffer ids = SDL_GetAudioPlaybackDevices();
        if (ids == null) return 0;
        try {
            for (int i = 0; i < ids.remaining(); i++) {
                if (name.equals(SDL_GetAudioDeviceName(ids.get(i)))) return ids.get(i);
            }
            return 0;
        } finally {
            nSDL_free(MemoryUtil.memAddress(ids));
        }
    }
}
