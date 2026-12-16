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

package cn.pingyuanren.gdx.backends.sdl3;

import cn.pingyuanren.gdx.backends.sdl3.audio.AudioApi;
import cn.pingyuanren.gdx.backends.sdl3.audio.SdlAudio;
import com.badlogic.gdx.Files.FileType;

/**
 * SDL3 后端应用配置（对齐官方 {@code Lwjgl3ApplicationConfiguration}，Apache 2.0, See AUTHORS）。
 * 继承 {@link SDL3WindowConfiguration}（主窗口的窗口级配置）。
 */
public class SDL3ApplicationConfiguration extends SDL3WindowConfiguration {

    public enum GLEmulation {
        GL20, GL30, GL31, GL32
    }

    /**
     * IME 界面由谁画（SDL 的 hint {@code SDL_IME_IMPLEMENTED_UI}，得在 SDL_Init 以前设——这个后端在自己的构造函数里设）。
     *
     * <p>SDL 只看这个字串里有没有 {@code composition}、{@code candidates} 两个词（逗号隔开可以都写）：写到的哪一类界面
     * 由<b>应用自己画</b>，没写到的交给系统 / 输入法；写别的字等于没写（2026-12-10 核对 SDL 的文档和 Windows 那份源码，
     * {@code src/video/windows/SDL_windowskeyboard.c} 的 {@code IME_Init} 就是两个 {@code SDL_strstr}）。</p>
     * <ul>
     *   <li>{@link #OS}（{@code "none"}）：组字中的文本、候选窗都由系统 / 输入法自己画（微软拼音原生的候选窗，与 GLFW 后端观感一致，默认）。
     *       <b>Windows 上 SDL 这时候不处理组合消息，一条 TextEditing 事件都不发</b>——应用想自己画组字中的文本也收不到，
     *       能看到什么全看输入法自己的界面；</li>
     *   <li>{@link #COMPOSITION}（{@code "composition"}，0.2.12 起）：应用自己画组字中的预编辑文本（SDL 发 TextEditing），
     *       候选窗还是系统的；</li>
     *   <li>{@link #SDL}：同 {@link #OS}。SDL3 在 Windows 上已经不自己画输入法界面了；以前写的值 {@code "1"} SDL 也不认，
     *       实际一直是系统原生；</li>
     *   <li>{@link #APP}：同 {@link #OS}（0.2.12 起）。本意是"应用全自己画"，那得写成 {@code "composition,candidates"}，
     *       还得应用自己处理候选事件（SDL_EVENT_TEXT_EDITING_CANDIDATES）——这个后端现在还没把候选事件往上抛，
     *       先不留这个口子，免得选了它候选窗一个都不出。</li>
     * </ul>
     */
    public enum ImeImplementedUi {
        OS("none"), SDL("none"), APP("none"),
        COMPOSITION("composition");

        final String value;

        ImeImplementedUi(String value) {
            this.value = value;
        }
    }

    GLEmulation glEmulation = GLEmulation.GL20;
    int gl30ContextMajorVersion = 3;
    int gl30ContextMinorVersion = 2;

    int r = 8, g = 8, b = 8, a = 8;
    int depth = 16, stencil = 0;
    int samples = 0;
    boolean transparentFramebuffer;

    int idleFPS = 60;
    int foregroundFPS = 0;

    boolean pauseWhenMinimized = true;
    boolean pauseWhenLostFocus = false;

    boolean disableAudio = false;

    int audioDeviceSimultaneousSources = 16;
    int audioDeviceBufferSize = 512;
    int audioDeviceBufferCount = 9;

    /** 声音走哪条路；缺省还是 OpenAL（和以前一模一样）。 */
    AudioApi audioApi = AudioApi.OPENAL;

    /** 网络请求最大线程数 */
    int maxNetThreads = Integer.MAX_VALUE;

    String preferencesDirectory = ".prefs/";
    FileType preferencesFileType = FileType.External;

    ImeImplementedUi imeUi = ImeImplementedUi.OS;

    /** 开启 GL debug output（驱动把 GL 调试消息打到 debugStream） */
    boolean debug = false;
    java.io.PrintStream debugStream = System.err;

    /**
     * 拖边框调整窗口大小时实时出帧（默认关）。关着时和官方 GLFW 后端一样：拖动中画面冻结，
     * 松手后立即刷新；开着时由 resize watch 在拖动过程中同步出帧。见 {@link #setLiveResizeRendering}。
     */
    boolean liveResizeRendering = false;

    static SDL3ApplicationConfiguration copy(SDL3ApplicationConfiguration config) {
        SDL3ApplicationConfiguration copy = new SDL3ApplicationConfiguration();
        copy.set(config);
        return copy;
    }

    void set(SDL3ApplicationConfiguration config) {
        setWindowConfiguration(config);
        glEmulation = config.glEmulation;
        gl30ContextMajorVersion = config.gl30ContextMajorVersion;
        gl30ContextMinorVersion = config.gl30ContextMinorVersion;
        r = config.r;
        g = config.g;
        b = config.b;
        a = config.a;
        depth = config.depth;
        stencil = config.stencil;
        samples = config.samples;
        transparentFramebuffer = config.transparentFramebuffer;
        idleFPS = config.idleFPS;
        foregroundFPS = config.foregroundFPS;
        pauseWhenMinimized = config.pauseWhenMinimized;
        pauseWhenLostFocus = config.pauseWhenLostFocus;
        disableAudio = config.disableAudio;
        audioDeviceSimultaneousSources = config.audioDeviceSimultaneousSources;
        audioDeviceBufferSize = config.audioDeviceBufferSize;
        audioDeviceBufferCount = config.audioDeviceBufferCount;
        audioApi = config.audioApi;
        maxNetThreads = config.maxNetThreads;
        preferencesDirectory = config.preferencesDirectory;
        preferencesFileType = config.preferencesFileType;
        imeUi = config.imeUi;
        debug = config.debug;
        debugStream = config.debugStream;
        liveResizeRendering = config.liveResizeRendering;
    }

    /** 设置 GL 仿真层级（默认 {@link GLEmulation#GL20}）。GL30+ 使用 core profile。 */
    public void useGL(GLEmulation emulation) {
        this.glEmulation = emulation;
    }

    /** GL30+ core profile 主/次版本（默认 3.2）。 */
    public void setGL30ContextVersion(int major, int minor) {
        this.gl30ContextMajorVersion = major;
        this.gl30ContextMinorVersion = minor;
    }

    /** 设置帧缓冲位深等属性。 */
    public void setFramebufferConfig(int r, int g, int b, int a, int depth, int stencil, int samples) {
        this.r = r;
        this.g = g;
        this.b = b;
        this.a = a;
        this.depth = depth;
        this.stencil = stencil;
        this.samples = samples;
    }

    /** @param transparent 帧缓冲是否透明 */
    public void setTransparentFramebuffer(boolean transparent) {
        this.transparentFramebuffer = transparent;
    }

    /** 无渲染请求时的空闲帧率（非连续渲染模式，默认 60）。 */
    public void setIdleFPS(int fps) {
        this.idleFPS = fps;
    }

    /** 前台目标帧率（0 = 不限，vSync 优先）。 */
    public void setForegroundFPS(int fps) {
        this.foregroundFPS = fps;
    }

    /** @param pause 最小化时是否 pause {@link com.badlogic.gdx.ApplicationListener}（默认 true） */
    public void setPauseWhenMinimized(boolean pause) {
        this.pauseWhenMinimized = pause;
    }

    /** @param pause 失焦时是否 pause {@link com.badlogic.gdx.ApplicationListener}（默认 false） */
    public void setPauseWhenLostFocus(boolean pause) {
        this.pauseWhenLostFocus = pause;
    }

    /** @param disable 完全禁用音频 */
    public void disableAudio(boolean disable) {
        this.disableAudio = disable;
    }

    /**
     * 音频设备的参数。走 OpenAL 的时候是它的音源数和 AudioDevice 的块大小、块数；走 SDL 的时候前一个还是"同时放几路音效"，
     * 后两个只管 AudioDevice 排队的长度（实际排的长度不超过 100 毫秒）。
     */
    public void setAudioConfig(int simultaneousSources, int bufferSize, int bufferCount) {
        this.audioDeviceSimultaneousSources = simultaneousSources;
        this.audioDeviceBufferSize = bufferSize;
        this.audioDeviceBufferCount = bufferCount;
    }

    /**
     * 声音走哪条路。缺省 {@link AudioApi#OPENAL}：和以前一模一样。
     *
     * <p>{@link AudioApi#SDL}：不开 OpenAL，输出走 SDL3 的音频设备，解码不占渲染线程，还能直接给字节数组和流
     * （那时候 {@code Gdx.audio} 是 {@link SdlAudio}）。</p>
     *
     * <p>系统属性 {@code -Dsdl3.audio=sdl|openal} 优先于这里，用来不改代码做对比。</p>
     */
    public void setAudioApi(AudioApi api) {
        this.audioApi = api == null ? AudioApi.OPENAL : api;
    }

    /** 声音走哪条路（不含 {@code -Dsdl3.audio} 的覆盖）。 */
    public AudioApi getAudioApi() {
        return audioApi;
    }

    /** Preferences 存储目录与文件类型（默认 ".prefs/"，External）。 */
    public void setPreferencesConfig(String preferencesDirectory, FileType preferencesFileType) {
        this.preferencesDirectory = preferencesDirectory;
        this.preferencesFileType = preferencesFileType;
    }

    /**
     * IME 界面由谁画（默认 {@link ImeImplementedUi#OS} 系统原生，与 GLFW 一致）。应用要自己画组字中的文本
     * （预编辑的拼音）就选 {@link ImeImplementedUi#COMPOSITION}，并且用 {@code SDL3Input.setTextInputDelegate} 接 TextEditing 事件。
     */
    public void setImeImplementedUi(ImeImplementedUi ui) {
        this.imeUi = ui;
    }

    /** 开启 GL debug output（需要 GL4.3+/KHR_debug 扩展，消息打到 debugStream）。 */
    public void enableGLDebugging(java.io.PrintStream debugStream) {
        this.debug = true;
        this.debugStream = debugStream;
    }

    /**
     * 拖边框调整窗口大小时是否实时出帧（默认 {@code false}）。
     *
     * <p>关着：和官方 GLFW 后端一样，拖动中画面冻结，松手后立即刷新。<br>
     * 开着：拖动过程中画面跟着走。做法是挂一个 SDL 事件监视器（{@code SDL_AddEventWatch}），系统消息进来、
     * 主循环还卡在 SDL 的事件泵里的时候，直接在监视器里出一帧——拖边框的模态循环正发生在那里，
     * 主循环自己是出不来帧的。</p>
     *
     * <p>系统属性 {@code -Dsdl3.liveResize=true|false} 优先于这里，用来不改代码做对比。</p>
     */
    public void setLiveResizeRendering(boolean enabled) {
        this.liveResizeRendering = enabled;
    }

    /** 拖边框调整窗口大小时是否实时出帧（不含 {@code -Dsdl3.liveResize} 的覆盖）。 */
    public boolean getLiveResizeRendering() {
        return liveResizeRendering;
    }
}
