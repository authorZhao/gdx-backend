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

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.audio.AudioDevice;
import com.badlogic.gdx.audio.AudioRecorder;
import com.badlogic.gdx.audio.Music;
import com.badlogic.gdx.audio.Sound;
import com.badlogic.gdx.backends.lwjgl3.audio.Lwjgl3Audio;
import com.badlogic.gdx.backends.lwjgl3.audio.OpenALLwjgl3Audio;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.Array;

import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * 走 SDL 的 {@code Gdx.audio}（{@link AudioApi#SDL}）。libGDX 的 {@link com.badlogic.gdx.Audio} 四个方法都在，
 * 另外三样是老路没有的。
 *
 * <p><b>一、声音不经过 OpenAL。</b>{@link AudioDevice}、{@link Music} 各是一条 SDL 音频流，{@link Sound} 们由
 * {@link SfxBus} 混成一条；重采样、格式转换、多路混合是 SDL 原生做的。Music 的解码在它自己的线程上，不占渲染线程。</p>
 *
 * <p><b>二、一个声音走哪条路可以单个选。</b>带 {@link AudioApi} 参数的 {@code newMusic / newSound / newAudioDevice}；
 * 选 OpenAL 的那些走第一次用到时才起来的 {@link #openal()}。文件来源、解码器两边是共用的。</p>
 *
 * <pre>{@code
 * SdlAudio audio = (SdlAudio) Gdx.audio;
 * Music bgm = audio.newMusic(bytes);                      // 内存里的一份 mp3 / ogg / wav，按内容认格式
 * Music sfx = audio.newMusic(() -> socket.getInputStream(), "网络流");   // 每次播放重新取
 * Sound hit = audio.newSound(Gdx.files.internal("hit.wav"), AudioApi.OPENAL);   // 这一个非要走 OpenAL
 * }</pre>
 *
 * <p><b>三、数据不一定是文件。</b>{@link AudioSource}：字节数组、{@link ByteBuffer}、一条 {@link InputStream}
 * （第一次读到内存里，之后可以反复放）、或者一个"每次给一条新流"的函数。{@link #newMusic(FileHandle)}
 * 也改成第一次读进内存以后不再碰磁盘。格式按内容认（wav / mp3 / ogg），应用可以 {@link AudioCodecs#register} 加自己的。</p>
 */
public final class SdlAudio implements Lwjgl3Audio {
    private final int simultaneousSources;
    private final int deviceBufferSize;
    private final int deviceBufferCount;
    private final SdlOutput output = new SdlOutput();
    private final SfxBus sfx;
    /** 放着的 Music：update() 要来找它们发放完的回调 */
    private final Array<SdlMusic> musics = new Array<>(false, 1, SdlMusic.class);
    private volatile boolean disposed;
    /** 设备开起来的时候在日志里说过了 */
    private volatile boolean announced;
    /** 老路；第一次有人点名要走 OpenAL 的时候才起 */
    private OpenALLwjgl3Audio openal;

    public SdlAudio() {
        this(16, 512, 9);
    }

    /**
     * @param simultaneousSources 同时放几路音效（满了把最早开始的让出来）；也是点名叫起来的 OpenAL 那路的音源数
     * @param deviceBufferSize    AudioDevice 一块多少字节（和老路同一个意思）
     * @param deviceBufferCount   AudioDevice 排几块（和老路同一个意思）；实际排的长度不超过 100 毫秒
     */
    public SdlAudio(int simultaneousSources, int deviceBufferSize, int deviceBufferCount) {
        this.simultaneousSources = Math.max(1, simultaneousSources);
        this.deviceBufferSize = Math.max(256, deviceBufferSize);
        this.deviceBufferCount = Math.max(1, deviceBufferCount);
        this.sfx = new SfxBus(this, this.simultaneousSources);
    }

    // ------------------------------------------------------------------
    // libGDX 的 Audio 接口
    // ------------------------------------------------------------------

    @Override
    public AudioDevice newAudioDevice(int sampleRate, boolean isMono) {
        return new SdlAudioDevice(this, sampleRate, isMono);
    }

    @Override
    public AudioRecorder newAudioRecorder(int samplingRate, boolean isMono) {
        if (!ensureOutput() && !output.ensureSubsystem()) return new SilentRecorder();
        try {
            return new SdlAudioRecorder(samplingRate, isMono);
        } catch (RuntimeException e) {
            report("打不开录音设备，录到的都是 0", e);
            return new SilentRecorder();
        }
    }

    @Override
    public Sound newSound(FileHandle file) {
        return newSound(AudioSource.of(file));
    }

    /** 文件第一次用到就整份读进内存，以后播放、循环不再读磁盘。 */
    @Override
    public Music newMusic(FileHandle file) {
        return newMusic(AudioSource.inMemory(file));
    }

    @Override
    public boolean switchOutputDevice(String deviceIdentifier) {
        return output.switchDevice(deviceIdentifier);
    }

    @Override
    public String[] getAvailableOutputDevices() {
        return output.devices();
    }

    /** 渲染线程上每一帧调一次：发放完的回调；点名叫起来的 OpenAL 那一路也在这儿续它的解码。 */
    @Override
    public void update() {
        synchronized (musics) {
            for (int i = 0, n = musics.size; i < n; i++) musics.items[i].update();
        }
        OpenALLwjgl3Audio other = openal;
        if (other != null) other.update();
    }

    /** 全收：先退所有 Music 的线程，再收流、设备。 */
    @Override
    public void dispose() {
        disposed = true;
        SdlMusic[] items;
        synchronized (musics) {
            items = new SdlMusic[musics.size];
            System.arraycopy(musics.items, 0, items, 0, items.length);
        }
        for (SdlMusic music : items) music.stop();
        synchronized (musics) {
            musics.clear();
        }
        sfx.close();
        output.close();
        OpenALLwjgl3Audio old = openal;
        openal = null;
        if (old != null) old.dispose();
    }
    // ------------------------------------------------------------------
    // 数据从哪儿来：字节数组、流、裸 PCM
    // ------------------------------------------------------------------

    /** 一份数据（wav / mp3 / ogg，按内容认格式）。格式不对、认不出，当场抛 {@code GdxRuntimeException}。 */
    public Music newMusic(AudioSource source) {
        return new SdlMusic(this, source);
    }

    public Music newMusic(byte[] data) {
        return newMusic(AudioSource.of(data));
    }

    /** position 到 limit 之间的数据；拷一份留下来。 */
    public Music newMusic(ByteBuffer data) {
        return newMusic(AudioSource.of(data));
    }

    /** 一条流：第一次读到内存里，之后可以反复放、循环、定位。 */
    public Music newMusic(InputStream stream) {
        return newMusic(AudioSource.of(stream));
    }

    /** 一份数据，整段解码留在内存里。 */
    public Sound newSound(AudioSource source) {
        return new SdlSound(this, AudioCodecs.decodeAll(source, AudioCodecs.MAX_DECODED_BYTES));
    }

    public Sound newSound(byte[] data) {
        return newSound(AudioSource.of(data));
    }

    public Sound newSound(ByteBuffer data) {
        return newSound(AudioSource.of(data));
    }

    public Sound newSound(InputStream stream) {
        return newSound(AudioSource.of(stream));
    }

    /** 现成的 PCM：16 位有符号，各个声道交错。数据不拷贝，给了以后别再改。 */
    public Sound newSoundFromPcm(short[] pcm, int channels, int sampleRate) {
        float[] samples = new float[pcm.length];
        for (int i = 0; i < pcm.length; i++) samples[i] = pcm[i] * (1f / 32768f);
        return newSoundFromPcm(samples, channels, sampleRate);
    }

    /** 现成的 PCM：-1..1 的浮点，各个声道交错。 */
    public Sound newSoundFromPcm(float[] pcm, int channels, int sampleRate) {
        if (channels < 1 || channels > 8) throw new IllegalArgumentException("声道数只能是 1 到 8：" + channels);
        if (sampleRate < 1000 || sampleRate > 768000) throw new IllegalArgumentException("采样率不对：" + sampleRate);
        if (pcm.length < channels) throw new IllegalArgumentException("一个采样帧都不够");
        return new SdlSound(this, pcm, channels, sampleRate);
    }

    // ------------------------------------------------------------------
    // 这一个走哪条路
    // ------------------------------------------------------------------

    public Music newMusic(FileHandle file, AudioApi api) {
        return newMusic(AudioSource.inMemory(file), api);
    }

    public Sound newSound(FileHandle file, AudioApi api) {
        return newSound(AudioSource.of(file), api);
    }

    public Music newMusic(AudioSource source, AudioApi api) {
        return api == AudioApi.OPENAL ? OpenALStreams.newMusic(openal(), source) : newMusic(source);
    }

    public Sound newSound(AudioSource source, AudioApi api) {
        return api == AudioApi.OPENAL ? OpenALStreams.newSound(openal(), source) : newSound(source);
    }

    public Music newMusic(byte[] data, AudioApi api) {
        return newMusic(AudioSource.of(data), api);
    }

    public Sound newSound(byte[] data, AudioApi api) {
        return newSound(AudioSource.of(data), api);
    }

    public AudioDevice newAudioDevice(int sampleRate, boolean isMono, AudioApi api) {
        return api == AudioApi.OPENAL ? openal().newAudioDevice(sampleRate, isMono) : newAudioDevice(sampleRate, isMono);
    }

    /** 老路（OpenAL）。第一次调用的时候起 OpenAL Soft；之后是同一个。 */
    public OpenALLwjgl3Audio openal() {
        synchronized (this) {
            if (openal == null) openal = new OpenALLwjgl3Audio(simultaneousSources, deviceBufferSize, deviceBufferCount);
            return openal;
        }
    }

    /** 这会儿正在放几路音效（同一个音效放两遍算两路）。满了会把最早开始的让出去，上限是 audioDeviceSimultaneousSources。 */
    public int activeSounds() {
        return sfx.voices();
    }

    /**
     * 输出设备的采样率（所有流在这儿混在一起）。设备还没开的话先开。
     * 想省掉 SDL 这头的重采样，就让 AudioDevice 和音效用这个采样率。
     */
    public int getOutputSampleRate() {
        return outputRate();
    }

    // ------------------------------------------------------------------
    // 包内
    // ------------------------------------------------------------------

    /** 没有输出设备（起不来，或者已经 dispose）。 */
    boolean noOutput() {
        return disposed || output.isDead();
    }

    boolean ensureOutput() {
        if (disposed || !output.ensureDevice()) return false;
        if (!announced) {
            // 第一次出声的时候说一声：用的是哪个驱动、什么采样率（自动化跑的时候看这一行就知道有没有真出声）
            announced = true;
            String info = "音频驱动 " + output.driver() + "，混音 " + output.rate() + " Hz，设备缓冲 "
                    + (int) output.bufferMillis() + " 毫秒";
            if (Gdx.app != null) Gdx.app.log("SDL3-audio", info);
            else System.out.println("[SDL3-audio] " + info);
        }
        return true;
    }

    /** SDL 实际在用的音频驱动（"wasapi"、"dummy"、"disk"……）；还没出过声是 null。 */
    public String getOutputDriver() {
        return output.driver();
    }

    /** 设备的采样率。设备还没开就先开。 */
    int outputRate() {
        ensureOutput();
        return output.rate();
    }

    /** 设备里正在播的那一个缓冲有多长（毫秒）。 */
    float outputBufferMillis() {
        return output.bufferMillis();
    }

    /** 建一条绑在设备上的流；没有设备返回 null。 */
    SdlStream createStream(PcmFormat format) {
        // 都从 ensureOutput 走：第一次出声的那句日志（用的哪个驱动）在那儿
        return ensureOutput() ? output.createStream(format) : null;
    }

    /** AudioDevice 该排多少（老路的意思：块大小 × 块数）。 */
    int deviceBufferBytes() {
        return deviceBufferSize * deviceBufferCount;
    }

    SfxBus bus() {
        return sfx;
    }

    void remember(SdlMusic music) {
        synchronized (musics) {
            musics.add(music);
        }
    }

    void forget(SdlMusic music) {
        synchronized (musics) {
            musics.removeValue(music, true);
        }
    }

    /** 后台线程上出的错：交给应用的日志。 */
    void report(String message, Throwable t) {
        if (Gdx.app != null) {
            Gdx.app.error("SDL3-audio", message, t);
        } else {
            System.err.println("[SDL3-audio] " + message + (t == null ? "" : "：" + t));
        }
    }

    /** 没有录音设备的时候用的：读出来都是 0。 */
    private static final class SilentRecorder implements AudioRecorder {
        @Override
        public void read(short[] samples, int offset, int numSamples) {
            int count = Math.min(numSamples, samples.length - offset);
            for (int i = 0; i < count; i++) samples[offset + i] = 0;
        }

        @Override
        public void dispose() {
        }
    }
}
