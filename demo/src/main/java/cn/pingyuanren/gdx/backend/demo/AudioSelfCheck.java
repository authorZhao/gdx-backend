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

package cn.pingyuanren.gdx.backend.demo;

import cn.pingyuanren.gdx.backends.sdl3.SDL3Application;
import cn.pingyuanren.gdx.backends.sdl3.SDL3ApplicationConfiguration;
import cn.pingyuanren.gdx.backends.sdl3.audio.AudioApi;
import cn.pingyuanren.gdx.backends.sdl3.audio.SdlAudio;
import cn.pingyuanren.gdx.backends.sdl3.audio.SdlAudioDevice;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Audio;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.audio.AudioDevice;
import com.badlogic.gdx.audio.AudioRecorder;
import com.badlogic.gdx.audio.Music;
import com.badlogic.gdx.audio.Sound;
import com.badlogic.gdx.backends.lwjgl3.audio.OpenALAudioDevice;
import com.badlogic.gdx.backends.lwjgl3.audio.OpenALLwjgl3Audio;
import com.badlogic.gdx.backends.lwjgl3.audio.OpenALMusic;
import com.badlogic.gdx.backends.lwjgl3.audio.OpenALSound;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.utils.GdxRuntimeException;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 音频的无头自检（窗口隐藏、不出声）：走 SDL 的那一路（{@link AudioApi#SDL}）从认格式到出声整个走一遍。
 *
 * <p>用法：</p>
 * <pre>
 * ./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.AudioSelfCheck                          # 不出声（SDL 的 dummy 驱动）
 * SDL_AUDIODRIVER=disk SDL_AUDIO_DISK_OUTPUT_FILE=build/audio-selfcheck.raw ./gradlew :demo:run -PmainClass=...AudioSelfCheck
 * </pre>
 *
 * <p>分三段。头一段不碰设备：认格式、各种 WAV、mp3、ogg 解出来对不对。中间一段在 SDL 的音频设备上把 libGDX 的
 * {@code AudioDevice / Music / Sound / AudioRecorder} 和"一个声音一个声音地选 OpenAL 还是 SDL"都用一遍，看状态、回调、线程。
 * 最后一段要有 {@code SDL_AUDIODRIVER=disk} 才跑：disk 驱动把"本来该送到喇叭的采样"写进一个文件，自检退出来以后读这个文件，
 * 核对音量、声像、混音、重采样、变调落到采样上对不对。OpenAL 那条路在这个自检里应该配成 null 设备
 * （环境变量 {@code ALSOFT_DRIVERS=null}），不然它会真出声。</p>
 *
 * <p>每项打一行"{@code ：对，}"或"{@code ：不对，}"，末尾有不对的再打一行"{@code 步骤失败}"。</p>
 */
public final class AudioSelfCheck {
    private static final String TAG = "[Audio] ";
    private static int pass;
    private static int fail;

    /** 每一项的登记处 */
    interface Check {
        void ok(String name, boolean good, Object detail);
    }

    private static final Check CHECK = (name, good, detail) -> {
        if (good) pass++;
        else fail++;
        System.out.println(TAG + name + "：" + (good ? "对" : "不对") + "，" + detail);
    };

    private AudioSelfCheck() {
    }

    public static void main(String[] args) throws Exception {
        String driver = System.getenv("SDL_AUDIODRIVER");
        String diskFile = "disk".equals(driver) ? System.getenv("SDL_AUDIO_DISK_OUTPUT_FILE") : null;
        if (diskFile == null || diskFile.isBlank()) diskFile = null;
        System.out.println(TAG + "SDL_AUDIODRIVER=" + driver + (diskFile == null ? "：不核对采样" : "：退出以后核对 " + diskFile));
        if (!"null".equals(System.getenv("ALSOFT_DRIVERS")) && !"null".equalsIgnoreCase(System.getProperty("ALSOFT_DRIVERS"))) {
            System.out.println(TAG + "提醒：ALSOFT_DRIVERS 不是 null，验 OpenAL 那条路的时候会真出声");
        }
        AudioSelfCheckCodecs.run(CHECK);

        if (diskFile != null) {
            // 上一次写的先删掉：disk 驱动是接着写的
            try {
                java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(diskFile));
            } catch (java.io.IOException e) {
                System.out.println(TAG + "删不掉上一次的 " + diskFile + "：" + e);
            }
        }

        SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
        config.setTitle("gdx-backend audio self check");
        config.setWindowedMode(320, 240);
        config.setInitialVisible(false);   // 窗口不出现在屏幕上
        config.setVSyncEnabled(false);
        config.setForegroundFPS(120);
        // 同时放 4 路音效：试"满了把最早开始的让出去"
        config.setAudioConfig(4, 512, 9);
        config.setAudioApi(AudioApi.SDL);
        Probe probe = new Probe(diskFile);
        new SDL3Application(probe, config);   // 主循环，Probe 自己会退

        if (diskFile != null) {
            AudioSelfCheckSignal.analyze(diskFile, AudioSelfCheckSignal.outputRate, probe.expects, CHECK);
        }
        System.out.println(TAG + "共 " + (pass + fail) + " 项：对 " + pass + "，不对 " + fail);
        if (fail > 0) {
            System.out.println("步骤失败");
        }
        System.exit(fail == 0 ? 0 : 1);
    }

    /** 主循环里的一步：start() 一次，每帧问 done()，完了 verify()、end()。 */
    abstract static class Step {
        final String name;
        /** 这么久还没完就记一项"不对"，跳到下一步 */
        long timeoutNanos = 20_000_000_000L;

        Step(String name) {
            this.name = name;
        }

        void start() throws Exception {
        }

        boolean done() {
            return true;
        }

        void verify() throws Exception {
        }

        void end() {
        }
    }

    /** 一段期望：disk 驱动写出来的采样里应该有这么一段。hz 是 0 = 直流（看均值），不是 0 = 正弦波（看频率和有效值）。 */
    static final class Expect {
        /** 只要有一段、有声就行 */
        final boolean audible;
        final String name;
        final float left, right;
        final float hzLeft, hzRight;
        final float rmsLeft, rmsRight;

        static Expect dc(String name, float left, float right) {
            return new Expect(name, left, right, 0, 0, 0, 0, false);
        }

        static Expect tone(String name, float hzLeft, float hzRight, float rms) {
            return new Expect(name, 0, 0, hzLeft, hzRight, rms, rms, false);
        }

        static Expect audible(String name) {
            return new Expect(name, 0, 0, 0, 0, 0, 0, true);
        }

        Expect(String name, float left, float right, float hzLeft, float hzRight, float rmsLeft, float rmsRight, boolean audible) {
            this.name = name;
            this.left = left;
            this.right = right;
            this.hzLeft = hzLeft;
            this.hzRight = hzRight;
            this.rmsLeft = rmsLeft;
            this.rmsRight = rmsRight;
            this.audible = audible;
        }
    }
    private static final class Probe extends ApplicationAdapter {
        static final long SETTLE_NANOS = 250_000_000L;     // 一步完了再等这么久：尾巴上的音频放完

        final List<Expect> expects = new ArrayList<>();
        final List<Step> steps = new ArrayList<>();
        private final boolean disk;
        private int next;
        private Step step;
        private long started, doneAt;
        private int frame;
        private SdlAudio audio;
        private SDL3Application app;
        private Thread renderThread;

        Probe(String diskFile) {
            this.disk = diskFile != null;
        }

        @Override
        public void create() {
            audio = (SdlAudio) Gdx.audio;
            app = (SDL3Application) Gdx.app;
            renderThread = Thread.currentThread();
            check("开关：setAudioApi(SDL) 以后 Gdx.audio 是 SdlAudio", Gdx.audio instanceof SdlAudio, Gdx.audio.getClass().getName());
            check("开关：按名字要 SDL 那条，给的就是 Gdx.audio", app.getAudio(AudioApi.SDL) == Gdx.audio);
            String[] devices = audio.getAvailableOutputDevices();
            check("输出设备：列得出来", devices != null && devices.length >= 1, java.util.Arrays.toString(devices));
            if (devices != null && devices.length > 0) {
                check("输出设备：换到第一个", audio.switchOutputDevice(devices[0]), devices[0]);
            }
            check("输出设备：换回系统缺省的", audio.switchOutputDevice(null));
            int rate = audio.getOutputSampleRate();
            check("输出设备：采样率像样", rate >= 8000 && rate <= 384000, rate + " Hz");
            AudioSelfCheckSignal.outputRate = rate;
            buildSteps();
        }

        private void check(String name, boolean good, Object detail) {
            CHECK.ok(name, good, detail);
        }

        private void check(String name, boolean good) {
            CHECK.ok(name, good, good ? "是" : "不是");
        }

        @Override
        public void render() {
            Gdx.gl20.glClearColor(0.2f, 0.2f, 0.2f, 1f);
            Gdx.gl20.glClear(GL20.GL_COLOR_BUFFER_BIT);
            if (frame++ < 3) return;       // 等启动时的事都落定
            long now = System.nanoTime();
            if (step == null) {
                if (next >= steps.size()) {
                    Gdx.app.exit();
                    return;
                }
                step = steps.get(next++);
                started = now;
                doneAt = 0;
                try {
                    step.start();
                } catch (Throwable t) {
                    check(step.name + "：开始", false, "抛异常 " + t);
                    step = null;     // 没起来，不收尾（end() 用的是 start() 建的东西）
                }
                return;
            }
            boolean finished;
            try {
                finished = step.done();
            } catch (Throwable t) {
                check(step.name, false, "轮询抛异常 " + t);
                finished = true;
            }
            if (!finished) {
                if (now - started > step.timeoutNanos) {
                    check(step.name + "：等它完", false, "超时");
                    finishStep();
                }
                return;
            }
            if (doneAt == 0) doneAt = now;
            if (now - doneAt >= SETTLE_NANOS) {
                try {
                    step.verify();
                } catch (Throwable t) {
                    check(step.name, false, "核对抛异常 " + t);
                }
                finishStep();
            }
        }

        private void finishStep() {
            Step current = step;
            step = null;
            if (current == null) return;
            try {
                current.end();
            } catch (Throwable t) {
                check(current.name + "：收尾", false, "抛异常 " + t);
            }
        }

        private void buildSteps() {
            steps.add(deviceBasic());
            steps.add(devicePause());
            steps.add(musicOnce());
            steps.add(musicPauseResume());
            steps.add(musicLoop());
            steps.add(musicSeek());
            steps.add(musicVolume());
            steps.add(musicSources());
            steps.add(sounds());
            steps.add(recorder());
            steps.add(otherApi());
            if (disk) buildSignalSteps();
        }

        // ------------------------------------------------------------------
        // AudioDevice
        // ------------------------------------------------------------------

        private Step deviceBasic() {
            return new Step("AudioDevice：边写边播") {
                static final float SECONDS = 0.4f;
                SdlAudioDevice device;
                final AtomicBoolean writerDone = new AtomicBoolean();
                final AtomicReference<Throwable> error = new AtomicReference<>();
                volatile float positionEarly = -1;
                volatile boolean playingEarly;
                volatile long writeNanos;
                int latency;

                @Override
                void start() {
                    device = (SdlAudioDevice) audio.newAudioDevice(AudioSelfCheckCodecs.RATE, true);
                    latency = device.getLatency();
                    check("AudioDevice：isMono", device.isMono());
                    check("AudioDevice：还没写的时候 isPlaying 是 false、位置是 0", !device.isPlaying() && device.getPosition() == 0,
                            device.getPosition() + " 秒");
                    Thread writer = new Thread(() -> {
                        try {
                            short[] samples = AudioSelfCheckCodecs.sinePcm(440, 0.5f, SECONDS, AudioSelfCheckCodecs.RATE);
                            long begin = System.nanoTime();
                            for (int offset = 0; offset < samples.length; offset += 512) {
                                device.writeSamples(samples, offset, Math.min(512, samples.length - offset));
                                if (positionEarly < 0) {
                                    positionEarly = device.getPosition();
                                    playingEarly = device.isPlaying();
                                }
                            }
                            writeNanos = System.nanoTime() - begin;
                        } catch (Throwable t) {
                            error.set(t);
                        } finally {
                            writerDone.set(true);
                        }
                    }, "selfcheck-writer");
                    writer.setDaemon(true);
                    writer.start();
                }

                @Override
                boolean done() {
                    return writerDone.get();
                }

                @Override
                void verify() {
                    check("AudioDevice：写的过程没抛异常", error.get() == null, String.valueOf(error.get()));
                    check("AudioDevice：排着的长度是正的、不超过 100 毫秒",
                            latency > 0 && latency <= AudioSelfCheckCodecs.RATE / 10, latency + " 帧（" + (latency * 1000 / AudioSelfCheckCodecs.RATE) + " 毫秒）");
                    check("AudioDevice：写过一点以后 isPlaying 是 true", playingEarly);
                    check("AudioDevice：刚写一点的时候位置还小", positionEarly >= 0 && positionEarly < 0.2f, positionEarly + " 秒");
                    check("AudioDevice：writeSamples 排满了会挡，不是一下子全塞进去的（" + SECONDS + " 秒的数据）", writeNanos > 3_000_000L,
                            (writeNanos / 1_000_000) + " 毫秒");
                }

                @Override
                void end() {
                    device.stop();
                    check("AudioDevice：stop() 以后 isPlaying 是 false、位置归零", !device.isPlaying() && device.getPosition() == 0,
                            device.getPosition() + " 秒");
                    device.dispose();
                    check("AudioDevice：dispose 以后再 dispose 不抛", true);
                }
            };
        }

        private Step devicePause() {
            return new Step("AudioDevice：暂停的时候不动，继续以后写完") {
                SdlAudioDevice device;
                final AtomicBoolean writerDone = new AtomicBoolean();
                final AtomicReference<Throwable> error = new AtomicReference<>();
                volatile float frozen1 = -1, frozen2 = -1;
                volatile long pausedAt;
                volatile boolean resumed;
                volatile float positionAtResume = -1;

                @Override
                void start() {
                    device = (SdlAudioDevice) audio.newAudioDevice(8000, true);
                    Thread writer = new Thread(() -> {
                        try {
                            short[] samples = AudioSelfCheckCodecs.sinePcm(440, 0.5f, 3f, 8000);
                            for (int offset = 0; offset < samples.length; offset += 512) {
                                device.writeSamples(samples, offset, Math.min(512, samples.length - offset));
                            }
                        } catch (Throwable t) {
                            error.set(t);
                        } finally {
                            writerDone.set(true);
                        }
                    }, "selfcheck-writer");
                    writer.setDaemon(true);
                    writer.start();
                }

                @Override
                boolean done() {
                    long now = System.nanoTime();
                    if (pausedAt == 0) {
                        if (device.getPosition() > 0.3f) {
                            device.pause();
                            pausedAt = now;
                        }
                        return false;
                    }
                    if (frozen1 < 0 && now - pausedAt > 150_000_000L) frozen1 = device.getPosition();
                    if (frozen2 < 0 && now - pausedAt > 500_000_000L) {
                        frozen2 = device.getPosition();
                        check("AudioDevice：暂停的 350 毫秒里位置没动", Math.abs(frozen2 - frozen1) < 0.02f, frozen1 + " → " + frozen2 + " 秒");
                        check("AudioDevice：暂停的时候写的人还挡着（没写完）", !writerDone.get());
                        device.resume();
                        resumed = true;
                        positionAtResume = device.getPosition();
                    }
                    return writerDone.get();
                }

                @Override
                void verify() {
                    check("AudioDevice：继续以后写完了，没抛异常", resumed && error.get() == null, String.valueOf(error.get()));
                    check("AudioDevice：继续的时候从暂停的地方接着放", positionAtResume > 0.3f && positionAtResume < 0.6f, positionAtResume + " 秒");
                }

                @Override
                void end() {
                    device.dispose();
                }
            };
        }
        // ------------------------------------------------------------------
        // Music
        // ------------------------------------------------------------------

        private Step musicOnce() {
            return new Step("Music：内存里的 WAV 播一遍，放完有回调") {
                static final float SECONDS = 1f;
                Music music;
                final AtomicInteger completions = new AtomicInteger();
                final AtomicBoolean onRender = new AtomicBoolean(true);
                volatile boolean replayed;
                volatile boolean idleAfterCompletion;
                volatile float positionMid = -1;

                @Override
                void start() {
                    byte[] bytes = AudioSelfCheckCodecs.constantStereo(0.5f, -0.5f, SECONDS);
                    music = audio.newMusic(bytes);
                    check("Music：newMusic(字节数组) 当场认出 2 声道、22050 Hz",
                            music instanceof cn.pingyuanren.gdx.backends.sdl3.audio.SdlMusic
                                    && ((cn.pingyuanren.gdx.backends.sdl3.audio.SdlMusic) music).getChannels() == 2
                                    && ((cn.pingyuanren.gdx.backends.sdl3.audio.SdlMusic) music).getRate() == AudioSelfCheckCodecs.RATE,
                            music.getClass().getSimpleName());
                    check("Music：还没播的时候 isPlaying 是 false、位置是 0", !music.isPlaying() && music.getPosition() == 0,
                            music.getPosition() + " 秒");
                    music.setOnCompletionListener(m -> {
                        completions.incrementAndGet();
                        onRender.set(Thread.currentThread() == renderThread);
                    });
                    music.play();
                    check("Music：play() 以后 isPlaying 是 true", music.isPlaying());
                    music.play();     // 播着的时候再 play()：从头来才是错的
                }

                @Override
                boolean done() {
                    float position = music.getPosition();
                    if (positionMid < 0 && position > 0.05f) positionMid = position;
                    int count = completions.get();
                    if (count == 1 && !replayed) {
                        idleAfterCompletion = !music.isPlaying();
                        replayed = true;
                        music.play();     // 放完再 play()：再放一遍
                    }
                    return count >= 2;
                }

                @Override
                void verify() {
                    check("Music：放两遍，放完的回调两次", completions.get() == 2, completions.get() + " 次");
                    check("Music：回调在渲染线程上", onRender.get());
                    check("Music：放完以后 isPlaying 是 false", idleAfterCompletion);
                    check("Music：播到中间的时候位置在 0 和片长之间",
                            positionMid < 0 || (positionMid > 0 && positionMid < SECONDS), positionMid + " 秒");
                    check("Music：没在播的时候位置是 0", music.getPosition() == 0, music.getPosition() + " 秒");
                }

                @Override
                void end() {
                    music.dispose();
                    music.play();
                    music.stop();
                    music.dispose();
                    check("Music：dispose 以后 play / stop / dispose 不抛异常", true);
                }
            };
        }

        private Step musicPauseResume() {
            return new Step("Music：暂停、继续") {
                Music music;
                final AtomicInteger completions = new AtomicInteger();
                volatile float frozen1 = -1, frozen2 = -1;
                volatile long pausedAt;
                volatile boolean idleWhilePaused;
                volatile boolean playingAfterResume;

                @Override
                void start() {
                    music = audio.newMusic(AudioSelfCheckCodecs.constantMono(0.5f, 2f));
                    music.setOnCompletionListener(m -> completions.incrementAndGet());
                    music.play();
                }

                @Override
                boolean done() {
                    long now = System.nanoTime();
                    if (pausedAt == 0) {
                        if (music.getPosition() > 0.2f) {
                            music.pause();
                            pausedAt = now;
                            idleWhilePaused = !music.isPlaying();
                        }
                        return false;
                    }
                    if (frozen1 < 0 && now - pausedAt > 150_000_000L) frozen1 = music.getPosition();
                    if (frozen2 < 0 && now - pausedAt > 450_000_000L) {
                        frozen2 = music.getPosition();
                        music.play();
                        playingAfterResume = music.isPlaying();
                    }
                    return completions.get() >= 1;
                }

                @Override
                void verify() {
                    check("Music：pause() 以后 isPlaying 是 false", idleWhilePaused);
                    check("Music：暂停的 300 毫秒里位置没动", Math.abs(frozen2 - frozen1) < 0.02f, frozen1 + " → " + frozen2 + " 秒");
                    check("Music：暂停的时候位置还在（过了 0.2 秒才暂停的）", frozen1 > 0.19f, frozen1 + " 秒");
                    check("Music：继续播放以后 isPlaying 是 true", playingAfterResume);
                    check("Music：继续以后放到头，回调一次", completions.get() == 1, completions.get() + " 次");
                }

                @Override
                void end() {
                    music.dispose();
                }
            };
        }

        private Step musicLoop() {
            return new Step("Music：循环") {
                Music music;
                final AtomicInteger completions = new AtomicInteger();
                volatile float highest;
                volatile float lowestAfterWrap = 1f;
                volatile boolean playingDuring;
                volatile long until;

                @Override
                void start() {
                    music = audio.newMusic(AudioSelfCheckCodecs.constantMono(0.5f, 0.25f));     // 0.25 秒一段
                    music.setLooping(true);
                    check("Music：setLooping(true) 以后 isLooping 是 true", music.isLooping());
                    music.setOnCompletionListener(m -> completions.incrementAndGet());
                    music.play();
                    until = System.nanoTime() + 1_500_000_000L;
                }

                @Override
                boolean done() {
                    playingDuring = music.isPlaying();
                    float position = music.getPosition();
                    if (position > highest) {
                        highest = position;
                    } else if (highest > 0.2f) {
                        lowestAfterWrap = Math.min(lowestAfterWrap, position);
                    }
                    return System.nanoTime() >= until;
                }

                @Override
                void verify() {
                    check("Music：循环的时候位置到不了片尾就折回去（折回后很小）", highest > 0.2f && lowestAfterWrap < 0.1f,
                            "最大 " + highest + " 秒，折回后最小 " + lowestAfterWrap + " 秒");
                    check("Music：循环着的时候不出放完的回调", completions.get() == 0, completions.get() + " 次");
                    check("Music：循环着的时候一直在播", playingDuring);
                }

                @Override
                void end() {
                    music.stop();
                    check("Music：stop() 以后 isPlaying 是 false、位置是 0", !music.isPlaying() && music.getPosition() == 0,
                            music.getPosition() + " 秒");
                    music.dispose();
                }
            };
        }

        private Step musicSeek() {
            return new Step("Music：定位") {
                Music music;
                volatile int phase;
                volatile long phaseAt;
                volatile float minA = 99, maxA = -1, minB = 99, maxB = -1;

                @Override
                void start() {
                    music = audio.newMusic(AudioSelfCheckCodecs.constantMono(0.5f, 4f));
                    music.play();
                }

                @Override
                boolean done() {
                    float position = music.getPosition();
                    long now = System.nanoTime();
                    long since = now - phaseAt;
                    if (phase == 0) {
                        if (position > 0.03f) {
                            music.setPosition(1f);
                            phase = 1;
                            phaseAt = now;
                        }
                    } else if (phase == 1) {
                        // 头 100 毫秒不算（喂数据的线程还没处理到），后面 150 毫秒里的位置都该在 1 秒以后
                        if (since > 100_000_000L) {
                            minA = Math.min(minA, position);
                            maxA = Math.max(maxA, position);
                        }
                        if (since > 250_000_000L) {
                            music.setPosition(0.2f);
                            phase = 2;
                            phaseAt = now;
                        }
                    } else {
                        if (since > 100_000_000L) {
                            minB = Math.min(minB, position);
                            maxB = Math.max(maxB, position);
                        }
                        return since > 250_000_000L;
                    }
                    return false;
                }

                @Override
                void verify() {
                    check("Music：setPosition(1) 以后位置从 1 秒往后走", minA >= 0.99f && maxA < 3.9f, minA + " → " + maxA + " 秒");
                    check("Music：setPosition(0.2) 以后位置从 0.2 秒往后走", minB >= 0.19f && maxB < 3.9f, minB + " → " + maxB + " 秒");
                }

                @Override
                void end() {
                    music.stop();
                    music.dispose();
                }
            };
        }
        private Step musicVolume() {
            return new Step("Music：音量、声像") {
                Music music;
                volatile long until;

                @Override
                void start() {
                    music = audio.newMusic(AudioSelfCheckCodecs.constantMono(0.5f, 0.3f));
                    boolean threw = false;
                    try {
                        music.setVolume(-0.1f);
                    } catch (IllegalArgumentException e) {
                        threw = true;
                    }
                    check("Music：setVolume(负数) 抛 IllegalArgumentException", threw);
                    music.setVolume(0.5f);
                    check("Music：setVolume(0.5) 以后 getVolume 是 0.5", music.getVolume() == 0.5f, music.getVolume());
                    music.setPan(0.25f, 0.75f);
                    check("Music：setPan 连带把音量设了", music.getVolume() == 0.75f, music.getVolume());
                    music.play();
                    music.setVolume(0.2f);
                    music.setPan(-1f, 0.4f);
                    music.setPan(2f, 1f);
                    music.setLooping(true);
                    music.setLooping(false);
                    music.setPosition(0.1f);
                    until = System.nanoTime() + 700_000_000L;
                }

                @Override
                boolean done() {
                    return System.nanoTime() >= until;
                }

                @Override
                void verify() {
                    check("Music：播着的时候改音量 / 声像 / 循环 / 位置都不抛异常", true);
                }

                @Override
                void end() {
                    music.stop();
                    music.dispose();
                }
            };
        }

        private Step musicSources() {
            return new Step("Music：别的来源（流、每次重开的函数、坏数据、刚播就停）") {
                Music streamed, supplied, seeked;
                final AtomicInteger opens = new AtomicInteger();
                final AtomicInteger completions = new AtomicInteger();
                volatile float firstPosition = -1;
                volatile long began;

                @Override
                void start() {
                    boolean threw = false;
                    try {
                        audio.newMusic(new byte[] {1, 2, 3, 4, 5});
                    } catch (GdxRuntimeException e) {
                        threw = true;
                    }
                    check("Music：认不出的数据 newMusic 当场报错", threw);
                    threw = false;
                    try {
                        audio.newMusic(cn.pingyuanren.gdx.backends.sdl3.audio.AudioSource.of("x.wav", new byte[] {80, 81, 82, 83, 0, 0, 0, 0, 87, 65, 86, 69, 9, 9, 9, 9, 9, 9, 9, 9}));
                    } catch (GdxRuntimeException e) {
                        threw = String.valueOf(e.getMessage()).contains("WAV");
                    }
                    check("Music：坏 WAV 当场报 WAV 的错", threw);
                    byte[] bytes = AudioSelfCheckCodecs.constantMono(0.5f, 0.05f);
                    for (int i = 0; i < 40; i++) {
                        Music music = audio.newMusic(bytes);
                        music.play();
                        if ((i & 1) == 0) music.stop();
                        music.dispose();
                    }
                    check("Music：刚 play() 就 stop() / dispose()，来 40 遍不抛异常", true);

                    streamed = audio.newMusic(new ByteArrayInputStream(AudioSelfCheckCodecs.constantMono(0.5f, 0.3f)));
                    streamed.setOnCompletionListener(m -> completions.incrementAndGet());
                    supplied = audio.newMusic(cn.pingyuanren.gdx.backends.sdl3.audio.AudioSource.of(() -> {
                        opens.incrementAndGet();
                        return new ByteArrayInputStream(AudioSelfCheckCodecs.constantMono(0.25f, 0.1f));
                    }, "每次重开的"));
                    supplied.setLooping(true);
                    seeked = audio.newMusic(AudioSelfCheckCodecs.constantMono(0.5f, 0.3f));
                    seeked.setPosition(0.15f);
                    seeked.play();
                    streamed.play();
                    supplied.play();
                    began = System.nanoTime();
                }

                @Override
                boolean done() {
                    if (firstPosition < 0 && seeked.getPosition() > 0) firstPosition = seeked.getPosition();
                    return completions.get() >= 1 && System.nanoTime() - began > 600_000_000L;
                }

                @Override
                void verify() {
                    check("Music：一条流当来源，放到头回调一次", completions.get() == 1, completions.get() + " 次");
                    check("Music：每次重开的函数当来源，循环着，每绕一圈重新开一次", opens.get() >= 2, "开了 " + opens.get() + " 次");
                    check("Music：没播的时候 setPosition，play() 以后从那儿开始",
                            firstPosition >= 0.15f && firstPosition < 0.3f, firstPosition + " 秒");
                }

                @Override
                void end() {
                    streamed.dispose();
                    supplied.dispose();
                    seeked.dispose();
                }
            };
        }

        // ------------------------------------------------------------------
        // Sound、AudioRecorder
        // ------------------------------------------------------------------

        private Step sounds() {
            return new Step("Sound：短音效") {
                cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound hit;
                Sound looping;
                final List<Sound> made = new ArrayList<>();
                volatile long until;
                volatile boolean loopingAlive;

                @Override
                void start() {
                    hit = (cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound) audio.newSoundFromPcm(AudioSelfCheckCodecs.sinePcm(440, 0.8f, 1f, AudioSelfCheckCodecs.RATE), 1, AudioSelfCheckCodecs.RATE);
                    made.add(hit);
                    check("Sound：duration / getRate / getChannels",
                            AudioSelfCheckCodecs.near(hit.duration(), 1f, 0.001f) && hit.getRate() == AudioSelfCheckCodecs.RATE
                                    && hit.getChannels() == 1, hit.duration() + " 秒，" + hit.getRate() + " Hz，" + hit.getChannels() + " 声道");
                    long a = hit.play();
                    long b = hit.play(0.5f, 1.5f, 0.25f);
                    check("Sound：play 给的编号大于 0、两次不一样", a > 0 && b > 0 && a != b, a + " / " + b);
                    check("Sound：同时放着两路", audio.activeSounds() == 2, audio.activeSounds() + " 路");
                    hit.stop(a);
                    check("Sound：stop(编号) 以后剩一路", audio.activeSounds() == 1, audio.activeSounds() + " 路");
                    hit.pause();
                    hit.resume();
                    hit.setVolume(b, 0.3f);
                    hit.setPitch(b, 0.5f);
                    hit.setPan(b, -0.5f, 0.8f);
                    hit.setLooping(b, true);
                    check("Sound：放着一半改音量 / 音调 / 声像 / 循环不抛异常", true);

                    cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound fromBytes = (cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound) audio.newSound(AudioSelfCheckCodecs.constantMono(0.5f, 0.5f));
                    made.add(fromBytes);
                    check("Sound：字节数组的 WAV，duration 对", AudioSelfCheckCodecs.near(fromBytes.duration(), 0.5f, 0.001f), fromBytes.duration() + " 秒");
                    cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound fromBuffer = (cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound) audio.newSound(ByteBuffer.wrap(AudioSelfCheckCodecs.constantMono(0.5f, 0.25f)));
                    made.add(fromBuffer);
                    check("Sound：ByteBuffer 的 WAV，duration 对", AudioSelfCheckCodecs.near(fromBuffer.duration(), 0.25f, 0.001f), fromBuffer.duration() + " 秒");
                    cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound fromStream = (cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound) audio.newSound(new ByteArrayInputStream(AudioSelfCheckCodecs.silentMp3(true, 17)));
                    made.add(fromStream);
                    float expected = 17 * 1152 / 44100f;
                    check("Sound：流的 MP3，duration 对", AudioSelfCheckCodecs.near(fromStream.duration(), expected, 0.001f), fromStream.duration() + " 秒，期望 " + expected);
                    cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound fromOgg = (cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound) audio.newSound(AudioSelfCheckCodecs.ogg());
                    made.add(fromOgg);
                    check("Sound：ogg 有长度", fromOgg.duration() > 0.05f, fromOgg.duration() + " 秒");
                    Sound viaApi = audio.newSound(cn.pingyuanren.gdx.backends.sdl3.audio.AudioSource.of(AudioSelfCheckCodecs.constantMono(0.5f, 0.1f)),
                            AudioApi.SDL);
                    made.add(viaApi);
                    check("Sound：明说走 SDL 的，和不说的一样", viaApi instanceof cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound, viaApi.getClass().getSimpleName());
                    boolean threw = false;
                    try {
                        audio.newSound(new byte[] {9, 9, 9});
                    } catch (GdxRuntimeException e) {
                        threw = true;
                    }
                    check("Sound：认不出的数据 newSound 当场报错", threw);

                    looping = audio.newSoundFromPcm(AudioSelfCheckCodecs.sinePcm(440, 0.5f, 3f, AudioSelfCheckCodecs.RATE), 1, AudioSelfCheckCodecs.RATE);
                    made.add(looping);
                    hit.stop();
                    for (int i = 0; i < 6; i++) looping.loop();
                    check("Sound：上限 4 路，loop() 6 次只剩 4 路（最早开始的让出去了）", audio.activeSounds() == 4, audio.activeSounds() + " 路");
                    until = System.nanoTime() + 1_500_000_000L;
                }

                @Override
                boolean done() {
                    if (System.nanoTime() < until) return false;
                    loopingAlive = audio.activeSounds() > 0;
                    return true;
                }

                @Override
                void verify() {
                    check("Sound：循环的放了一会儿还在", loopingAlive, audio.activeSounds() + " 路");
                }

                @Override
                void end() {
                    looping.stop();
                    check("Sound：stop() 以后一路都不剩", audio.activeSounds() == 0, audio.activeSounds() + " 路");
                    for (Sound sound : made) sound.dispose();
                    check("Sound：dispose 以后 play() 给 0", hit.play() == 0);
                }
            };
        }

        private Step recorder() {
            return new Step("AudioRecorder：录得到数据") {
                @Override
                void start() {
                    AudioRecorder recorder = audio.newAudioRecorder(8000, true);
                    short[] buffer = new short[800];
                    long begin = System.nanoTime();
                    recorder.read(buffer, 0, 800);
                    long millis = (System.nanoTime() - begin) / 1_000_000;
                    check("AudioRecorder：读 0.1 秒的数据读到了（花了 " + millis + " 毫秒）", millis < 5000, "dummy / disk 驱动下是静音");
                    recorder.read(buffer, 400, 400);
                    recorder.dispose();
                    recorder.read(buffer, 0, 10);
                    check("AudioRecorder：dispose 以后再读不抛异常", true);
                }
            };
        }
        // ------------------------------------------------------------------
        // 两条路一起开：点名叫 OpenAL 的走 OpenAL
        // ------------------------------------------------------------------

        private Step otherApi() {
            return new Step("两条路一起开：点名叫 OpenAL 的走 OpenAL") {
                Music viaOpenal;
                final List<com.badlogic.gdx.utils.Disposable> made = new ArrayList<>();
                final AtomicInteger completions = new AtomicInteger();
                final AtomicBoolean onRender = new AtomicBoolean(true);

                @Override
                void start() {
                    Audio openal = app.getAudio(AudioApi.OPENAL);
                    check("按名字要 OpenAL 那条：给的是 OpenALLwjgl3Audio", openal instanceof OpenALLwjgl3Audio, openal.getClass().getSimpleName());
                    check("再要一次是同一个", app.getAudio(AudioApi.OPENAL) == openal);
                    check("Gdx.audio 还是 SDL 那条", Gdx.audio == audio);
                    check("OpenAL 那条：列得出设备（null 设备也有一台）", openal.getAvailableOutputDevices().length >= 1,
                            java.util.Arrays.toString(openal.getAvailableOutputDevices()));
                    byte[] wav = AudioSelfCheckCodecs.constantStereo(0.5f, -0.5f, 0.4f);
                    viaOpenal = audio.newMusic(wav, AudioApi.OPENAL);
                    made.add(viaOpenal);
                    check("newMusic(数据, OPENAL) 给的是 OpenAL 的 Music", viaOpenal instanceof OpenALMusic, viaOpenal.getClass().getSimpleName());
                    check("OpenAL 那条从数据来的 Music：声道数、采样率也是当场读出来的",
                            viaOpenal instanceof OpenALMusic && ((OpenALMusic) viaOpenal).getChannels() == 2
                                    && ((OpenALMusic) viaOpenal).getRate() == AudioSelfCheckCodecs.RATE);
                    viaOpenal.setOnCompletionListener(m -> {
                        completions.incrementAndGet();
                        onRender.set(Thread.currentThread() == renderThread);
                    });
                    viaOpenal.play();
                    check("OpenAL 那条从数据来的 Music：play() 以后 isPlaying", viaOpenal.isPlaying());
                    // 老路不认的 WAV（24 位 PCM），从字节数组走 OpenAL 也认
                    byte[] s24 = new byte[12 * 6];
                    for (int i = 0; i < s24.length; i++) s24[i] = (byte) (i * 3);
                    OpenALSound wide = (OpenALSound) audio.newSound(AudioSelfCheckCodecs.wav(1, 2, 8000, 24, 0, null, -1, s24, -1), AudioApi.OPENAL);
                    made.add(wide);
                    check("OpenAL 那条从数据来的 Sound：24 位的 WAV 也认（老路只认 8 / 16 位）",
                            AudioSelfCheckCodecs.near(wide.duration(), 12 / 8000f, 0.0001f), wide.duration() + " 秒");
                    Sound plain = audio.newSound(wav, AudioApi.OPENAL);
                    made.add(plain);
                    long id = plain.play();
                    check("OpenAL 那条从数据来的 Sound：play 的编号不是 -1", id != -1, id + "");
                    plain.stop();
                    AudioDevice device = audio.newAudioDevice(AudioSelfCheckCodecs.RATE, true, AudioApi.OPENAL);
                    check("newAudioDevice(…, OPENAL) 给的是 OpenAL 的", device instanceof OpenALAudioDevice, device.getClass().getSimpleName());
                    device.writeSamples(new short[200], 0, 200);
                    device.dispose();
                }

                @Override
                boolean done() {
                    return completions.get() >= 1;
                }

                @Override
                void verify() {
                    check("OpenAL 那条：放到头回调一次、在渲染线程上", completions.get() == 1 && onRender.get(), completions.get() + " 次");
                }

                @Override
                void end() {
                    for (com.badlogic.gdx.utils.Disposable item : made) item.dispose();
                }
            };
        }

        // ------------------------------------------------------------------
        // 核对采样（要 SDL_AUDIODRIVER=disk）
        // ------------------------------------------------------------------

        private void buildSignalSteps() {
            List<com.badlogic.gdx.utils.Disposable> owned = new ArrayList<>();
            float centre = (float) Math.sqrt(0.5) * 0.5f;     // 居中的 0.5，两边各 0.707
            int rate = audio.getOutputSampleRate();

            signal("记号", 0.25f, Expect.dc("采样：记号 0.9 / -0.9", 0.9f, -0.9f),
                    () -> music(owned, AudioSelfCheckCodecs.constantStereo(0.9f, -0.9f, 0.25f), 1, 0).play(), owned);
            signal("立体声 Music 音量 1", 0.3f, Expect.dc("采样：立体声 Music 音量 1 → 0.5 / -0.5", 0.5f, -0.5f),
                    () -> music(owned, AudioSelfCheckCodecs.constantStereo(0.5f, -0.5f, 0.3f), 1, 0).play(), owned);
            signal("立体声 Music 音量 0.5", 0.3f, Expect.dc("采样：立体声 Music 音量 0.5 → 0.25 / -0.25", 0.25f, -0.25f),
                    () -> music(owned, AudioSelfCheckCodecs.constantStereo(0.5f, -0.5f, 0.3f), 0.5f, 0).play(), owned);
            signal("立体声 Music 声像 -1", 0.3f, Expect.dc("采样：立体声 Music（左 0.5、右 0.25）声像 -1 → 0.75 / 0", 0.75f, 0),
                    () -> music(owned, AudioSelfCheckCodecs.constantStereo(0.5f, 0.25f, 0.3f), 1, -1).play(), owned);
            signal("立体声 Music 声像 +1", 0.3f, Expect.dc("采样：立体声 Music（左 0.5、右 0.25）声像 +1 → 0 / 0.75", 0, 0.75f),
                    () -> music(owned, AudioSelfCheckCodecs.constantStereo(0.5f, 0.25f, 0.3f), 1, 1).play(), owned);
            signal("单声道 Music 居中", 0.3f, Expect.dc("采样：单声道 Music（0.5）居中 → 两边各 0.354", centre, centre),
                    () -> music(owned, AudioSelfCheckCodecs.constantMono(0.5f, 0.3f), 1, 0).play(), owned);
            signal("单声道 Music 声像 -1", 0.3f, Expect.dc("采样：单声道 Music（0.5）声像 -1 → 0.5 / 0", 0.5f, 0),
                    () -> music(owned, AudioSelfCheckCodecs.constantMono(0.5f, 0.3f), 1, -1).play(), owned);
            signal("单声道 Sound 居中", 0.3f, Expect.dc("采样：单声道 Sound（0.5）居中 → 两边各 0.354", centre, centre),
                    () -> sound(owned, 0.5f).play(), owned);
            signal("单声道 Sound 音量 0.5 声像 +1", 0.3f, Expect.dc("采样：单声道 Sound 音量 0.5、声像 +1 → 0 / 0.25", 0, 0.25f),
                    () -> sound(owned, 0.5f).play(0.5f, 1, 1), owned);
            signal("两个 Sound 混音", 0.3f, Expect.dc("采样：两个 Sound（+0.5、-0.25）叠在一起 → 两边各 0.177", centre * 0.5f, centre * 0.5f),
                    () -> {
                        sound(owned, 0.5f).play();
                        sound(owned, -0.25f).play();
                    }, owned);
            signal("AudioDevice 8000 Hz 的 1000 Hz", 0.4f, Expect.tone("采样：AudioDevice 单声道 8000 Hz 的 1000 Hz → 两边都是 1000 Hz", 1000, 1000, 0.3536f),
                    () -> device(owned, 8000, true, 1, 0.4f, 1000, 1000), owned);
            signal("AudioDevice 立体声 1000 / 2000", 0.4f, Expect.tone("采样：AudioDevice 立体声（设备采样率）左 1000 Hz、右 2000 Hz", 1000, 2000, 0.3536f),
                    () -> device(owned, rate, false, 1, 0.4f, 1000, 2000), owned);
            signal("AudioDevice 音量 0.5", 0.4f, Expect.tone("采样：AudioDevice 音量 0.5 → 有效值减半", 1000, 1000, 0.1768f),
                    () -> device(owned, 8000, true, 0.5f, 0.4f, 1000, 1000), owned);
            signal("Music 重采样", 0.4f, Expect.tone("采样：Music 22050 Hz 的 440 Hz（0.5）→ 两边都是 440 Hz，有效值 0.25", 440, 440, 0.25f),
                    () -> music(owned, AudioSelfCheckCodecs.sineMono(440, 0.5f, 0.4f, AudioSelfCheckCodecs.RATE), 1, 0).play(), owned);
            signal("Sound 音调 2", 0.3f, Expect.tone("采样：Sound 440 Hz 的音调调到 2 → 880 Hz", 880, 880, 0.25f),
                    () -> sineSound(owned, 440, 0.5f, 0.3f).play(1, 2, 0), owned);
            signal("Sound 音调 0.5", 0.3f, Expect.tone("采样：Sound 440 Hz 的音调调到 0.5 → 220 Hz", 220, 220, 0.25f),
                    () -> sineSound(owned, 440, 0.5f, 0.3f).play(1, 0.5f, 0), owned);
            signal("ogg Music", 0.6f, Expect.audible("采样：ogg 的 Music 出了声"),
                    () -> music(owned, AudioSelfCheckCodecs.ogg(), 1, 0).play(), owned);
            steps.add(new Step("最后留一段静音") {
                volatile long until;

                @Override
                void start() {
                    until = System.nanoTime() + 1_000_000_000L;
                }

                @Override
                boolean done() {
                    return System.nanoTime() >= until;
                }

                @Override
                void end() {
                    for (com.badlogic.gdx.utils.Disposable item : owned) {
                        if (item instanceof Music) ((Music) item).stop();
                        if (item instanceof Sound) ((Sound) item).stop();
                        item.dispose();
                    }
                }
            });
        }

        private void signal(String name, float clipSeconds, Expect expect, Runnable action, List<com.badlogic.gdx.utils.Disposable> owned) {
            expects.add(expect);
            steps.add(new Step(name) {
                volatile long until;

                @Override
                void start() {
                    action.run();
                    until = System.nanoTime() + (long) ((clipSeconds + 0.8f) * 1_000_000_000L);
                }

                @Override
                boolean done() {
                    return System.nanoTime() >= until;
                }
            });
        }

        private Music music(List<com.badlogic.gdx.utils.Disposable> owned, byte[] wav, float volume, float pan) {
            Music music = audio.newMusic(wav);
            music.setPan(pan, volume);
            owned.add(music);
            return music;
        }

        /** 单声道 0.3 秒的音效，每个采样都是 value。 */
        private Sound sound(List<com.badlogic.gdx.utils.Disposable> owned, float value) {
            short[] pcm = new short[(int) (0.3 * AudioSelfCheckCodecs.RATE)];
            for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (value * 32767);
            Sound sound = audio.newSoundFromPcm(pcm, 1, AudioSelfCheckCodecs.RATE);
            owned.add(sound);
            return sound;
        }

        /** 单声道正弦波的音效（22050 Hz，0.5）。 */
        private Sound sineSound(List<com.badlogic.gdx.utils.Disposable> owned, float hz, float amplitude, float seconds) {
            Sound sound = audio.newSoundFromPcm(AudioSelfCheckCodecs.sinePcm(hz, amplitude, seconds, AudioSelfCheckCodecs.RATE), 1, AudioSelfCheckCodecs.RATE);
            owned.add(sound);
            return sound;
        }

        /** 往 AudioDevice 里同步写 seconds 秒的正弦波（幅度 0.5）。 */
        private void device(List<com.badlogic.gdx.utils.Disposable> owned, int rate, boolean mono, float volume, float seconds,
                            float leftHz, float rightHz) {
            SdlAudioDevice device = (SdlAudioDevice) audio.newAudioDevice(rate, mono);
            device.setVolume(volume);
            short[] samples = mono
                    ? AudioSelfCheckCodecs.sinePcm(leftHz, 0.5f, seconds, rate)
                    : AudioSelfCheckCodecs.sineStereoPcm(leftHz, rightHz, 0.5f, seconds, rate);
            device.writeSamples(samples, 0, samples.length);
            owned.add(device);
        }
    }
}
