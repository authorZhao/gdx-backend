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

import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;

/**
 * 音效的混音台（包内可见）：所有正在放的 {@link SdlSound} 在这儿用 Java 混成一条「32 位浮点、立体声、设备采样率」的流，
 * 交给 SDL。
 *
 * <p>为什么音效不一条声音开一条 SDL 的流：SDL 的流只有一路音量，没有左右声像，变音调要靠改播放速度；
 * 音效要的恰恰是这些——{@code play(volume, pitch, pan)}、放一半改音量改声像、说停就停、循环。自己混这几样都是
 * 一个乘法的事，而且混出来的数在 Java 这边能直接验。流是设备采样率的，SDL 这头什么都不用换。</p>
 *
 * <p>线程：有声音的时候有一条「SDL3-sfx」，一回混一块（256 帧）排进流里；没有声音两秒以后它就退，流也收了。</p>
 */
final class SfxBus implements Runnable {
    /** 一回混多少帧 */
    static final int CHUNK_FRAMES = 256;
    /** 没有声音以后再活这么久就收摊（毫秒） */
    private static final long IDLE_MILLIS = 2000;

    private final SdlAudio audio;
    private final int maxVoices;
    private final Object lock = new Object();
    private final ArrayList<Voice> voices = new ArrayList<>();
    private final float[] mix = new float[CHUNK_FRAMES * 2];
    private final float[] gains = new float[4];
    private final long[] ids = {0};

    private PcmFormat format;
    private SdlStream stream;
    private Thread thread;
    private boolean closed;
    /** 混出来的采样的中转（原生内存） */
    private ByteBuffer buffer;
    private FloatBuffer floats;
    /** 这一串相连的块里头一块是什么时候混的（时间轴的零点）；0 = 还没起头 */
    private long runStartNanos;
    /** 时间轴上已经混了多少帧 */
    private long runFrames;
    /** 刚起头、正在那 2 毫秒的等待里 */
    private boolean warming;

    SfxBus(SdlAudio audio, int maxVoices) {
        this.audio = audio;
        this.maxVoices = Math.max(1, maxVoices);
    }

    /**
     * 开一路。
     *
     * @return 这一路的编号；放不了（没有输出设备）返回 0
     */
    long add(SdlSound sound, boolean looping, float volume, float pitch, float pan) {
        synchronized (lock) {
            if (closed || audio.noOutput() || !ensureRunning()) return 0;
            if (voices.size() >= maxVoices) {
                // 满了：把最早开始的那一路让出来（老路是停掉最久没重放的那个音源）
                Voice oldest = voices.get(0);
                for (Voice voice : voices) {
                    if (voice.started < oldest.started) oldest = voice;
                }
                voices.remove(oldest);
            }
            Voice voice = new Voice(sound, ++ids[0], looping, volume, pitch, pan, format.sampleRate);
            if (runStartNanos != 0) {
                // 同一块还在混的时候进来的：这一块里已经过去的那点时间，它先补上静音，和比它早一点 play() 的那几路对齐
                double timeline = (System.nanoTime() - runStartNanos) * format.sampleRate * 1e-9;
                voice.position = -Math.min(CHUNK_FRAMES, Math.max(0, timeline - runFrames));
            }
            voices.add(voice);
            lock.notifyAll();
            return voice.id;
        }
    }

    Voice find(long id) {
        synchronized (lock) {
            for (int i = voices.size() - 1; i >= 0; i--) {
                Voice voice = voices.get(i);
                if (voice.id == id) return voice;
            }
            return null;
        }
    }

    void stop(long id) {
        synchronized (lock) {
            for (int i = voices.size() - 1; i >= 0; i--) {
                if (voices.get(i).id == id) voices.remove(i);
            }
        }
    }

    void stopAll(SdlSound sound) {
        synchronized (lock) {
            voices.removeIf(voice -> voice.sound == sound);
        }
    }

    void setPausedAll(SdlSound sound, boolean paused) {
        synchronized (lock) {
            for (Voice voice : voices) {
                if (voice.sound == sound) voice.paused = paused;
            }
            lock.notifyAll();
        }
    }

    void forget(SdlSound sound) {
        stopAll(sound);
    }

    /** 叫醒混音台（暂停的那几路里有的又要放了）。 */
    void poke() {
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    /** 整个收掉（SdlAudio.dispose 的时候）。 */
    void close() {
        SdlStream target;
        ByteBuffer nativeBuffer;
        synchronized (lock) {
            closed = true;
            voices.clear();
            target = stream;
            stream = null;
            nativeBuffer = buffer;
            buffer = null;
            floats = null;
            lock.notifyAll();
        }
        if (target != null) target.destroy();
        if (nativeBuffer != null) MemoryUtil.memFree(nativeBuffer);
    }

    /** 在跑的这几路。 */
    int voices() {
        synchronized (lock) {
            return voices.size();
        }
    }

    /** 线程在不在。 */
    boolean running() {
        synchronized (lock) {
            return thread != null && thread.isAlive();
        }
    }

    /** 线程没在跑就起一条；流还没开就开。没有输出设备返回 false。 */
    private boolean ensureRunning() {
        if (closed || !audio.ensureOutput()) return false;
        if (thread != null && thread.isAlive()) return true;
        if (stream == null) {
            format = new PcmFormat(2, audio.outputRate(), true);
            SdlStream created = audio.createStream(format);
            if (created == null) return false;
            buffer = MemoryUtil.memAlloc(CHUNK_FRAMES * 8).order(ByteOrder.nativeOrder());
            floats = buffer.asFloatBuffer();
            stream = created;
        }
        Thread fresh = new Thread(this, "SDL3-sfx");
        fresh.setDaemon(true);
        thread = fresh;
        fresh.start();
        return true;
    }

    @Override
    public void run() {
        int chunkBytes = format.frameSize() * CHUNK_FRAMES;
        float chunkMillis = CHUNK_FRAMES * 1000f / format.sampleRate;
        // 流里至少得排着一个设备缓冲再多一块：设备一回要取一整个缓冲，流里不够，缺的那截就是静音（声音会一顿一顿的）
        int minimumChunks = Math.max(2, (int) Math.ceil(audio.outputBufferMillis() / chunkMillis) + 1);
        int limitChunks = minimumChunks;
        float overshoot = 0;
        long idleSince = 0;
        while (true) {
            SdlStream target;
            Voice[] batch;
            synchronized (lock) {
                if (closed || (target = stream) == null) break;
                if (voices.isEmpty()) {
                    runStartNanos = 0;
                    warming = false;
                    long now = System.currentTimeMillis();
                    if (idleSince == 0) {
                        idleSince = now;
                    } else if (now - idleSince >= IDLE_MILLIS) {
                        break;
                    }
                    waitLocked(50);
                    continue;
                }
                idleSince = 0;
                int limit = chunkBytes * limitChunks;
                int queued = target.queued();
                if (queued >= limit) {
                    // 排够了：等到差不多剩一块的时候再混
                    long want = Math.max(1, (long) (format.seconds(queued - limit + chunkBytes) * 1000f));
                    long before = System.nanoTime();
                    waitLocked(want);
                    // 这台机器的觉睡得不准（Windows 上碰到过 1 毫秒的觉睡 15 毫秒的）就多排几块，别断
                    float extra = (System.nanoTime() - before) / 1_000_000f - want;
                    overshoot = Math.max(extra, overshoot * 0.95f);
                    limitChunks = Math.max(minimumChunks, Math.min(minimumChunks + 8, minimumChunks + (int) Math.ceil(overshoot / chunkMillis)));
                    continue;
                }
                if (queued == 0 && runStartNanos == 0 && !warming) {
                    // 刚起头：先等 2 毫秒，把同一帧里先后 play() 的几路凑齐了一起出声
                    warming = true;
                    waitLocked(2);
                    continue;
                }
                if (queued == 0) {
                    // 流空了：时间轴从这一块重新起算
                    warming = false;
                    runStartNanos = System.nanoTime();
                    runFrames = 0;
                }
                batch = voices.toArray(new Voice[0]);
            }
            // 混的时候不拿着锁：应用那边这时候 play() 进来的，排在下一块里
            java.util.Arrays.fill(mix, 0f);
            for (Voice voice : batch) {
                if (voice.paused) continue;
                try {
                    voice.render(mix, gains);
                } catch (RuntimeException e) {
                    // 这一路的数据有毛病：把它撤了，别的照放（混音台不能死）
                    audio.report("混音的时候出错，这一路音效撤了", e);
                    voice.finished = true;
                }
            }
            synchronized (lock) {
                if (closed || stream != target) break;
                floats.position(0);
                floats.put(mix);
                buffer.clear();
                target.put(buffer);
                runFrames += CHUNK_FRAMES;
                for (Voice voice : batch) {
                    if (voice.finished) voices.remove(voice);
                }
            }
        }
        // 收摊
        SdlStream mine = null;
        ByteBuffer leftover = null;
        boolean again;
        synchronized (lock) {
            thread = null;
            runStartNanos = 0;
            again = !closed && !voices.isEmpty();
            if (!again) {
                mine = stream;
                stream = null;
                leftover = buffer;
                buffer = null;
                floats = null;
            }
        }
        if (again) {
            // 退到一半又有声音进来了（它看到这条线程还活着就没另起）：接着来
            synchronized (lock) {
                ensureRunning();
            }
            return;
        }
        if (mine != null) mine.destroy();
        if (leftover != null) MemoryUtil.memFree(leftover);
    }

    private void waitLocked(long millis) {
        try {
            lock.wait(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closed = true;
        }
    }

    /** 正在放的一路音效。字段都是音效那条线程随时改的，混音台每次混之前重新读。 */
    static final class Voice {
        final SdlSound sound;
        final long id;
        final long started;
        /** 混音台的采样率（音效自己的采样率换算到这儿） */
        private final float busRate;
        volatile boolean looping;
        volatile boolean paused;
        volatile float volume;
        volatile float pitch;
        volatile float pan;
        /** 读到第几帧了（小数）；负数 = 还没轮到它出声，先补这么多帧的静音 */
        double position;
        boolean finished;

        Voice(SdlSound sound, long id, boolean looping, float volume, float pitch, float pan, float busRate) {
            this.sound = sound;
            this.id = id;
            this.started = id;
            this.busRate = busRate;
            this.looping = looping;
            this.volume = volume;
            this.pitch = pitch;
            this.pan = pan;
        }

        /** 把接下来 mix.length / 2 帧叠到 mix 上（左右交错）。放完了置 finished。 */
        void render(float[] mix, float[] gains) {
            float[] data = sound.samples;
            int channels = sound.channels;
            int frames = sound.frames;
            // 每出一帧读几帧 = 音调 ×（音效的采样率 / 混音台的采样率）：22050 Hz 的音效在 44100 的台上，原调子每出一帧读半帧
            float step = pitch > 0 ? pitch * sound.sampleRate / busRate : 1f;
            boolean loop = looping;
            float v = volume;
            float toLeft, toRight, crossLeft, crossRight;
            if (channels == 1) {
                Panning.mono(pan, gains);
                toLeft = v * gains[0];
                toRight = v * gains[1];
                crossLeft = crossRight = 0;
            } else {
                Panning.stereo(pan, gains);
                toLeft = v * gains[0];       // 左声道 → 左耳
                crossLeft = v * gains[1];    // 右声道 → 左耳
                toRight = v * gains[2];      // 左声道 → 右耳
                crossRight = v * gains[3];   // 右声道 → 右耳
            }
            // 读得快（调高了）的时候先平均几个采样，免得高频折回来刺耳
            int smooth = step > 3f ? 4 : step > 1.5f ? 2 : 1;
            double pos = position;
            int count = mix.length / 2;
            int i = 0;
            for (; i < count; i++) {
                if (pos < 0) {
                    pos += step;      // 还没轮到它
                    continue;
                }
                if (pos >= frames) {
                    if (!loop) break;
                    pos -= frames;      // 帧数是整数，小数部分带过去，接缝上不跳
                }
                int index = (int) pos;
                int next = index + 1 < frames ? index + 1 : loop ? 0 : index;
                if (channels == 1) {
                    float sample;
                    if (smooth == 1) {
                        float t = (float) (pos - index);
                        sample = data[index] + (data[next] - data[index]) * t;
                    } else {
                        sample = average(data, index, 1, 0, smooth, frames, loop);
                    }
                    mix[2 * i] += sample * toLeft;
                    mix[2 * i + 1] += sample * toRight;
                } else {
                    float leftSample, rightSample;
                    if (smooth == 1) {
                        float t = (float) (pos - index);
                        int a = index * 2, b = next * 2;
                        leftSample = data[a] + (data[b] - data[a]) * t;
                        rightSample = data[a + 1] + (data[b + 1] - data[a + 1]) * t;
                    } else {
                        leftSample = average(data, index, 2, 0, smooth, frames, loop);
                        rightSample = average(data, index, 2, 1, smooth, frames, loop);
                    }
                    mix[2 * i] += leftSample * toLeft + rightSample * crossLeft;
                    mix[2 * i + 1] += leftSample * toRight + rightSample * crossRight;
                }
                pos += step;
            }
            position = i < count ? 0 : pos;
            finished = i < count;
        }

        /** 从第 frame 帧起，连续 count 帧、第 channel 个声道的平均。 */
        private static float average(float[] data, int frame, int channels, int channel, int count, int frames, boolean loop) {
            float sum = 0;
            for (int k = 0; k < count; k++) {
                int f = frame + k;
                if (f >= frames) {
                    if (!loop) f = frames - 1;
                    else f -= frames;
                }
                sum += data[f * channels + channel];
            }
            return sum / count;
        }
    }
}
