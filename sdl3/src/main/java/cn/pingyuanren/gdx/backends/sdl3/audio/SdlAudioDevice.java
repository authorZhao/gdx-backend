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

import com.badlogic.gdx.audio.AudioDevice;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * libGDX 的 {@link AudioDevice}：应用自己开一条线程往里写 PCM（16 位）。底下是一条 SDL 音频流。
 *
 * <p>和 OpenAL 那边的 {@code OpenALAudioDevice} 是一套用法：{@code writeSamples} 排队排满了就挡在那儿，等设备取走一点再写；
 * 没写过之前不开设备。不同的地方：</p>
 * <ul>
 *   <li>排队到多少算满由时间定（最多 100 毫秒，高采样率下和老的一样是 bufferSize × bufferCount 字节）：
 *       8000 Hz 单声道这种老路要排 4608 字节才挡，那是 288 毫秒的延迟；</li>
 *   <li>{@link #pause()} / {@link #resume()} 真管用（老路是空的）：暂停的时候写的人等着，和管子堵住一样；</li>
 *   <li>设备半天不取数据（被拔了、坏了）的时候 {@code writeSamples} 直接返回，不把调用的人卡死。</li>
 * </ul>
 */
public class SdlAudioDevice implements AudioDevice {
    /** 设备这么久不取数据就当它不在了 */
    private static final long STALL_NANOS = 3_000_000_000L;
    /** 最长排多少（秒） */
    private static final float MAX_BUFFER_SECONDS = 0.1f;

    private final SdlAudio audio;
    private final int sampleRate;
    private final boolean mono;
    private final PcmFormat format;
    /** 排到这么多就先不写了 */
    private final int limitBytes;

    /** 状态标志；写的人在这儿等 */
    private final Object state = new Object();
    /** 两个线程同时写：一批一批来，不交错 */
    private final Object writing = new Object();
    private SdlStream stream;
    private float volume = 1;
    private boolean playing;
    /** stop() 的时候加一：正写着的那一批作废 */
    private int epoch;
    private boolean paused;
    private boolean disposed;
    /** 一共交出去多少字节 */
    private long written;
    /** setPosition 设的起点 */
    private float positionBase;
    /** short[] / float[] 换成字节的中转 */
    private byte[] bytes;
    /** 字节 → 原生内存的中转 */
    private ByteBuffer scratch;

    SdlAudioDevice(SdlAudio audio, int sampleRate, boolean isMono) {
        this.audio = audio;
        this.sampleRate = sampleRate;
        this.mono = isMono;
        this.format = new PcmFormat(isMono ? 1 : 2, sampleRate, false);
        int wanted = format.bytes(MAX_BUFFER_SECONDS);
        this.limitBytes = Math.max(format.frameSize(), Math.min(audio.deviceBufferBytes(), wanted));
    }

    @Override
    public void writeSamples(short[] samples, int offset, int numSamples) {
        int count = Math.min(numSamples, samples.length - offset);
        if (count <= 0) return;
        byte[] b = bytes;
        if (b == null || b.length < count * 2) b = bytes = new byte[Math.max(count * 2, 4096)];
        for (int i = 0; i < count; i++) {
            short sample = samples[offset + i];
            b[2 * i] = (byte) sample;
            b[2 * i + 1] = (byte) (sample >> 8);
        }
        writeSamples(b, 0, count * 2);
    }

    @Override
    public void writeSamples(float[] samples, int offset, int numSamples) {
        int count = Math.min(numSamples, samples.length - offset);
        if (count <= 0) return;
        byte[] b = bytes;
        if (b == null || b.length < count * 2) b = bytes = new byte[Math.max(count * 2, 4096)];
        for (int i = 0; i < count; i++) {
            float sample = samples[offset + i];
            int value = (int) (Math.max(-1f, Math.min(1f, sample)) * 32767);
            b[2 * i] = (byte) value;
            b[2 * i + 1] = (byte) (value >> 8);
        }
        writeSamples(b, 0, count * 2);
    }

    /** 直接给 16 位小端的字节。 */
    public void writeSamples(byte[] data, int offset, int length) {
        if (length < 0) throw new IllegalArgumentException("length cannot be < 0.");
        if (length == 0) return;
        synchronized (writing) {
            SdlStream target = prepare();
            if (target == null) return;
            int myEpoch;
            synchronized (state) {
                myEpoch = epoch;
            }
            ByteBuffer buffer = scratch;
            int done = 0;
            while (done < length) {
                if (!awaitRoom(target, myEpoch)) return;
                int n = Math.min(length - done, buffer.capacity());
                buffer.clear();
                buffer.put(data, offset + done, n);
                buffer.flip();
                target.put(buffer);
                done += n;
                synchronized (state) {
                    written += n;
                    playing = true;
                }
            }
        }
    }
    /** 第一次写的时候开流。已经 dispose 了、或者没有设备，返回 null。 */
    private SdlStream prepare() {
        synchronized (state) {
            if (disposed) return null;
            if (stream != null) return stream;
            SdlStream created = audio.createStream(format);
            if (created == null) return null;
            scratch = MemoryUtil.memAlloc(4096).order(ByteOrder.nativeOrder());
            created.setGain(volume);
            created.setPaused(paused);
            if (disposed) {
                created.destroy();
                return null;
            }
            stream = created;
            return created;
        }
    }

    /**
     * 等到流里排队的降下来。
     *
     * @return false = 这一批不写了：被 stop / dispose 了，或者设备半天不取数据
     */
    private boolean awaitRoom(SdlStream target, int epoch) {
        long waitingSince = 0;
        int lastQueued = -1;
        while (true) {
            long now = System.nanoTime();
            boolean hold;
            synchronized (state) {
                if (disposed || epoch != this.epoch) return false;
                hold = paused;
            }
            int queued = target.queued();
            if (queued <= limitBytes) return true;
            if (!hold) {
                // 没暂停的时候队列得在往下走；半天不动就是设备不在了
                if (queued != lastQueued) {
                    lastQueued = queued;
                    waitingSince = now;
                } else if (waitingSince == 0) {
                    waitingSince = now;
                } else if (now - waitingSince > STALL_NANOS) {
                    return false;
                }
            } else {
                waitingSince = 0;
            }
            long sleep = Math.max(1, Math.min(10, (queued - limitBytes) * 1000L / format.bytesPerSecond()));
            synchronized (state) {
                try {
                    state.wait(sleep);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
    }

    /** 不出了，排队的全丢；再写从头来。 */
    public void stop() {
        SdlStream target;
        synchronized (state) {
            epoch++;
            written = 0;
            positionBase = 0;
            playing = false;
            target = stream;
            state.notifyAll();
        }
        if (target != null) target.clear();
    }

    public boolean isPlaying() {
        synchronized (state) {
            return playing;
        }
    }

    @Override
    public void setVolume(float volume) {
        synchronized (state) {
            this.volume = volume;
        }
        SdlStream target = stream;
        if (target != null) target.setGain(volume);
    }

    /** 已经放到第几秒了（写进去的减去还排着的）。 */
    public float getPosition() {
        long done;
        SdlStream target;
        float base;
        synchronized (state) {
            if (!playing) return 0;
            done = written;
            base = positionBase;
            target = stream;
        }
        return base + format.seconds(done - (target == null ? 0 : target.queued()));
    }

    public void setPosition(float position) {
        synchronized (state) {
            positionBase = position;
        }
    }

    public int getChannels() {
        return format.channels;
    }

    public int getRate() {
        return sampleRate;
    }

    @Override
    public boolean isMono() {
        return mono;
    }

    /** 排着的有多少帧（这么久以内的声音停不下来）。 */
    @Override
    public int getLatency() {
        return limitBytes / format.frameSize();
    }

    @Override
    public void pause() {
        SdlStream target;
        synchronized (state) {
            paused = true;
            target = stream;
        }
        if (target != null) target.setPaused(true);
    }

    @Override
    public void resume() {
        SdlStream target;
        synchronized (state) {
            paused = false;
            target = stream;
            state.notifyAll();
        }
        if (target != null) target.setPaused(false);
    }

    @Override
    public void dispose() {
        SdlStream target;
        ByteBuffer buffer;
        synchronized (state) {
            if (disposed) return;
            disposed = true;
            playing = false;
            epoch++;
            state.notifyAll();
        }
        // 等正写着的那一批收尾（它看到 disposed 就不写了），再放中转缓冲
        synchronized (writing) {
            target = stream;
            stream = null;
            buffer = scratch;
            scratch = null;
        }
        if (target != null) target.destroy();
        if (buffer != null) MemoryUtil.memFree(buffer);
    }
}
