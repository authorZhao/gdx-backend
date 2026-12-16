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
import com.badlogic.gdx.utils.GdxRuntimeException;

/**
 * libGDX 的 {@link Music}（比较长的音频，边放边解），底下是一条 SDL 音频流加一条喂数据的线程。
 *
 * <p>和 OpenAL 那边的 {@code OpenALMusic} 用法、状态都一样（play / pause / stop / 循环 / 音量 / 声像 / 定位 / 放完的回调）。
 * 不同的地方：</p>
 * <ul>
 *   <li>解码不占渲染线程。老路是每帧在 {@code audio.update()} 里解一块（在渲染线程上）；这儿是自己的线程解了往 SDL 的流里排，
 *       主循环卡住（拖窗口的时候）音乐照放。渲染线程只管发放完的回调；</li>
 *   <li>数据源是 {@link AudioSource}：可以是内存里的字节数组、一条流，不一定非得是文件；</li>
 *   <li>定位（{@link #setPosition}）：WAV 和 ogg 直接跳过去；mp3 没法跳，回到开头边解边丢（和老路一样）。</li>
 * </ul>
 *
 * <p>线程：每 {@link #play()} 一次起一条"喂数据的线程"（下文叫一代），放完、{@link #stop()}、{@link #dispose()} 它就退。
 * 老的那一代退的时候只收自己的东西，不碰新的。</p>
 */
public class SdlMusic implements Music {
    /** 流里排多少音频（毫秒）。主循环卡住、解码慢一点都靠这些顶着 */
    private static final float BUFFER_MILLIS = 250f;
    private static int threads;

    private final SdlAudio audio;
    private final AudioSource source;
    /** 解出来的 PCM 的样子 */
    private final PcmFormat format;
    /** 交给 SDL 的样子：单声道的扩成立体声（声像要左右各乘一个数） */
    private final PcmFormat streamFormat;

    private final Object lock = new Object();
    private volatile boolean looping;
    private volatile float volume = 1;
    private volatile float pan;
    private volatile OnCompletionListener onCompletionListener;

    // 下面这些都在 lock 上改
    /** play() 过，还没 pause / stop / 放完 */
    private boolean playing;
    private volatile boolean paused;
    private boolean disposed;
    /** 每次从头播加一；喂数据的线程靠它知道自己是不是已经过时了 */
    private int generation;
    private Feeder feeder;
    /** 排队的定位请求；-1 = 没有 */
    private float seekTo = -1;
    /** 还没播的时候定的位置，play() 的时候从这儿开始 */
    private float pendingStart;
    /** 放完了，等渲染线程发回调 */
    private boolean completed;
    /** 最后一个采样到喇叭的时刻（System.nanoTime） */
    private long completeAt;
    /** 这一代的流 */
    private SdlStream stream;
    /** 这一代一共交出去多少字节（按解码出来的格式算；循环着也不清零，定位的时候才清） */
    private long fed;
    /** 交出去的那些字节，时间从哪儿算 */
    private float fedBase;
    /** 第一圈到头的时候放到第几秒了；还没绕过是 -1 */
    private float loopStart = -1;
    /** 一圈多长（秒） */
    private float loopLength;
    /** 这一圈是从第几个交出去的字节开始的 */
    private long passStart;

    SdlMusic(SdlAudio audio, AudioSource source) {
        this.audio = audio;
        // 先解一下头：格式不对当场报错（老路在 newMusic 的时候就报），顺便拿到采样率 / 声道数
        try (PcmDecoder decoder = AudioCodecs.open(source)) {
            this.format = decoder.format();
            this.streamFormat = new PcmFormat(format.channels == 1 ? 2 : format.channels, format.sampleRate,
                    format.floatingPoint);
        }
        this.source = source;
        audio.remember(this);     // update() 要来找它发放完的回调
    }

    PcmFormat format() {
        return format;
    }

    AudioSource source() {
        return source;
    }

    @Override
    public void play() {
        synchronized (lock) {
            if (paused) {
                paused = false;
                playing = true;
                if (stream != null) stream.setPaused(false);
                lock.notifyAll();
                return;
            }
            if (disposed || playing || audio.noOutput()) return;
            playing = true;
            completed = false;
            Feeder fresh = new Feeder(++generation, pendingStart);
            pendingStart = 0;
            feeder = fresh;
            fresh.start();
        }
    }

    @Override
    public void pause() {
        synchronized (lock) {
            if (!playing) return;
            paused = true;
            playing = false;
            if (stream != null) stream.setPaused(true);
        }
    }

    @Override
    public void stop() {
        synchronized (lock) {
            playing = false;
            paused = false;
            completed = false;
            generation++;            // 正在跑的那一代过时了，它自己收尾
            feeder = null;
            lock.notifyAll();
        }
    }

    @Override
    public boolean isPlaying() {
        synchronized (lock) {
            return playing;
        }
    }

    @Override
    public void setLooping(boolean isLooping) {
        looping = isLooping;
    }

    @Override
    public boolean isLooping() {
        return looping;
    }

    /** @param volume 不能小于 0。 */
    @Override
    public void setVolume(float volume) {
        if (volume < 0) throw new IllegalArgumentException("volume cannot be < 0: " + volume);
        this.volume = volume;
        applyGain();
    }

    @Override
    public float getVolume() {
        return volume;
    }

    @Override
    public void setPan(float pan, float volume) {
        this.volume = volume;
        this.pan = Math.max(-1f, Math.min(1f, pan));
        applyGain();
    }

    /** 定位。还没播的时候定下的位置，下一次 {@link #play()} 从那儿开始（老路这时候什么都不做）。 */
    @Override
    public void setPosition(float position) {
        if (position < 0) position = 0;
        synchronized (lock) {
            if (!playing && !paused) {
                pendingStart = position;
                return;
            }
            seekTo = position;
            lock.notifyAll();
        }
    }

    @Override
    public float getPosition() {
        SdlStream target;
        long done;
        float base, wrap, length;
        boolean on;
        synchronized (lock) {
            on = playing || paused;
            target = stream;
            done = fed;
            base = fedBase;
            wrap = loopStart;
            length = loopLength;
        }
        if (!on) return 0;
        if (target == null) return base;
        // 流里排的是"交给 SDL 的那些字节"：单声道的流是扩成立体声的，换算回解码出来的字节数
        long queued = target.queued() * (long) format.frameSize() / streamFormat.frameSize();
        float seconds = base + format.seconds(done - queued);
        if (wrap >= 0 && seconds >= wrap && length > 0) {
            // 循环着：折回到这一圈里（一圈 = 从定位的地方到第一圈到头的地方）
            seconds = base + (seconds - base) % length;
        }
        return Math.max(0, seconds);
    }

    @Override
    public void setOnCompletionListener(OnCompletionListener listener) {
        onCompletionListener = listener;
    }

    @Override
    public void dispose() {
        stop();
        synchronized (lock) {
            disposed = true;
        }
        onCompletionListener = null;
        audio.forget(this);
    }

    /** 声道数。 */
    public int getChannels() {
        return format.channels;
    }

    /** 采样率。 */
    public int getRate() {
        return format.sampleRate;
    }

    /** 渲染线程上每一帧调一次：发放完的回调。 */
    void update() {
        OnCompletionListener listener = onCompletionListener;
        boolean fire;
        synchronized (lock) {
            fire = completed && System.nanoTime() >= completeAt;
            if (fire) completed = false;
        }
        if (fire && listener != null) listener.onCompletion(this);
    }
    private void applyGain() {
        SdlStream target;
        synchronized (lock) {
            target = stream;
        }
        if (target != null) target.setGain(volume);
    }

    /** 喂数据的线程：解码、按节奏交给 SDL。一代一个：play() 一次起一条，放完、stop()、dispose() 它就退。 */
    private final class Feeder extends Thread {
        private final int myGeneration;
        private final float start;
        private final String name = source.name();

        Feeder(int generation, float start) {
            super("SDL3-music-" + threads++);
            setDaemon(true);
            this.myGeneration = generation;
            this.start = start;
        }

        @Override
        public void run() {
            SdlStream mine = null;
            PcmDecoder decoder = null;
            try {
                decoder = AudioCodecs.open(source);
                if (!decoder.format().equals(format)) {
                    throw new GdxRuntimeException("音频格式变了：" + name);
                }
                mine = audio.createStream(streamFormat);
                if (mine == null) return;      // 没有输出设备
                synchronized (lock) {
                    if (myGeneration != generation) return;     // 还没开始就被 stop() 了
                    stream = mine;
                    fed = 0;
                    fedBase = start;
                }
                mine.setGain(volume);
                pump(mine, decoder);
            } catch (Throwable t) {
                boolean wanted;
                synchronized (lock) {
                    wanted = myGeneration == generation;
                }
                if (wanted) audio.report("放不了：" + name, t);
            } finally {
                // 只收自己这一代的东西；新的那一代（stop() 以后马上又 play()）不归这儿管
                closeQuietly(decoder);
                if (mine != null) mine.destroy();
                synchronized (lock) {
                    if (myGeneration == generation) {
                        stream = null;
                        feeder = null;
                        playing = false;
                        paused = false;
                        lock.notifyAll();
                    }
                }
            }
        }

        private void pump(SdlStream mine, PcmDecoder decoder) throws Exception {
            int frame = format.frameSize();
            int target = format.bytes(BUFFER_MILLIS / 1000f);
            int chunk = Math.max(frame * 64, target / 4);
            chunk -= chunk % frame;
            byte[] buffer = new byte[chunk];
            byte[] stereo = format.channels == 1 ? new byte[chunk * 2] : buffer;
            float[] gains = new float[2];

            float from;
            synchronized (lock) {
                from = seekTo >= 0 ? seekTo : start;
                seekTo = -1;
            }
            seek(mine, decoder, from, buffer, true);

            boolean drained = false;
            while (true) {
                float want = 0;
                boolean seekPending = false;
                synchronized (lock) {
                    if (myGeneration != generation) return;      // stop() 了
                    seekPending = seekTo >= 0;
                    if (seekPending) {
                        want = seekTo;
                        seekTo = -1;
                    } else if (paused) {
                        lock.wait(250);                           // 暂停着：等人家来叫
                    }
                }
                if (seekPending) {
                    seek(mine, decoder, want, buffer, false);
                    drained = false;
                    continue;
                }
                if (paused) continue;

                if (drained) {
                    // 数据都交出去了：等最后一个采样出喇叭
                    if (mine.queued() > 0) {
                        nap(5);
                        continue;
                    }
                    long at = System.nanoTime() + (long) (audio.outputBufferMillis() * 1_000_000f);
                    synchronized (lock) {
                        if (myGeneration != generation) return;
                        completed = true;
                        completeAt = at;
                        playing = false;
                    }
                    return;
                }
                int queued = mine.queued();
                if (queued >= target) {
                    // 排够了：睡到剩下一半的时候再喂
                    float spare = format.seconds(queued - target / 2) * 1000f;
                    nap(Math.max(2, (long) Math.min(spare, 50)));
                    continue;
                }
                int n = decoder.read(buffer, 0, buffer.length);
                if (n < 0) {
                    if (looping) {
                        decoder.reset();
                        synchronized (lock) {
                            // fed 不清零：流里还排着上一圈的尾巴，清了位置就倒着走了。第一圈到头的时刻记下来，算位置的时候折回去
                            if (loopStart < 0) {
                                loopStart = fedBase + format.seconds(fed);
                                loopLength = format.seconds(fed - passStart);
                            }
                            passStart = fed;
                        }
                        continue;
                    }
                    mine.flush();       // 重采样器里压着的最后几个采样放出来
                    drained = true;
                    continue;
                }
                byte[] out;
                int count;
                if (format.channels == 1) {
                    Panning.mono(pan, gains);
                    count = Panning.expandMono(buffer, 0, n, stereo, format, gains[0], gains[1]);
                    out = stereo;
                } else {
                    if (pan != 0 && format.channels == 2) {
                        Panning.applyStereo(buffer, 0, n, format.floatingPoint, pan);
                    }
                    out = buffer;
                    count = n;
                }
                mine.put(out, 0, count);
                synchronized (lock) {
                    fed += n;
                }
            }
        }

        /**
         * 跳到第 seconds 秒：排队的全丢，解码器回到能直接跳到的地方（跳不到就回到开头边解边丢）。
         *
         * @param fresh 解码器刚打开、还在开头
         */
        private void seek(SdlStream mine, PcmDecoder decoder, float seconds, byte[] buffer, boolean fresh)
                throws Exception {
            mine.clear();
            synchronized (lock) {
                fed = 0;
                fedBase = seconds;
                loopStart = -1;
                loopLength = 0;
                passStart = 0;
            }
            if (seconds <= 0) {
                if (!fresh && !decoder.seek(0)) decoder.reset();
                return;
            }
            if (decoder.seek(seconds)) return;
            decoder.reset();
            long left = format.bytes(seconds);
            while (left > 0) {
                int n = decoder.read(buffer, 0, (int) Math.min(buffer.length, left));
                if (n < 0) break;
                left -= n;
            }
        }

        /** 睡一会儿；这中间 stop() / 定位 / 继续播放会马上叫醒。睡了以后这一代已经过时的话返回 false。 */
        private boolean nap(long millis) {
            synchronized (lock) {
                try {
                    if (myGeneration == generation) lock.wait(millis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return myGeneration == generation;
            }
        }
    }

    private static void closeQuietly(PcmDecoder decoder) {
        if (decoder == null) return;
        try {
            decoder.close();
        } catch (Throwable ignored) {
        }
    }
}
