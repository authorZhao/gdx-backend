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

import com.badlogic.gdx.Application;
import com.badlogic.gdx.ApplicationListener;
import com.badlogic.gdx.ApplicationLogger;
import com.badlogic.gdx.Audio;
import com.badlogic.gdx.Files;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.LifecycleListener;
import com.badlogic.gdx.Net;
import com.badlogic.gdx.Preferences;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationLogger;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3FileHandle;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Files;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Net;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3NativesLoader;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Preferences;
import com.badlogic.gdx.backends.lwjgl3.audio.Lwjgl3Audio;
import com.badlogic.gdx.backends.lwjgl3.audio.OpenALLwjgl3Audio;
import com.badlogic.gdx.backends.lwjgl3.audio.mock.MockAudio;
import cn.pingyuanren.gdx.backends.sdl3.audio.AudioApi;
import cn.pingyuanren.gdx.backends.sdl3.audio.SdlAudio;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.GdxRuntimeException;
import com.badlogic.gdx.utils.ObjectMap;
import org.lwjgl.opengl.GL;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_EventFilterI;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.Callback;
import org.lwjgl.system.MemoryUtil;

import java.io.File;

import static org.lwjgl.sdl.SDLEvents.*;
import static org.lwjgl.sdl.SDLEvents.SDL_EVENT_DROP_BEGIN;
import static org.lwjgl.sdl.SDLEvents.SDL_EVENT_DROP_COMPLETE;
import static org.lwjgl.sdl.SDLEvents.SDL_EVENT_WINDOW_FIRST;
import static org.lwjgl.sdl.SDLEvents.SDL_EVENT_WINDOW_LAST;
import static org.lwjgl.sdl.SDLInit.SDL_INIT_EVENTS;
import static org.lwjgl.sdl.SDLInit.SDL_INIT_VIDEO;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_ALWAYS_ON_TOP;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_BORDERLESS;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_HIDDEN;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_MAXIMIZED;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_OPENGL;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_RESIZABLE;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_TRANSPARENT;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOWPOS_CENTERED;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_SetAttribute;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_ALPHA_SIZE;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_BLUE_SIZE;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_PROFILE_CORE;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_DEPTH_SIZE;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_DOUBLEBUFFER;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_GREEN_SIZE;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_MULTISAMPLEBUFFERS;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_MULTISAMPLESAMPLES;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_RED_SIZE;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_SHARE_WITH_CURRENT_CONTEXT;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_STENCIL_SIZE;

/**
 * {@link Application} 的 SDL3 实现（主循环/多窗口结构对齐官方 {@code Lwjgl3Application}，
 * Apache 2.0, See AUTHORS）。窗口/事件/输入走 SDL3；GL 转发、Files/Net/Preferences、
 * OpenAL 音频复用从官方后端原样拷贝的零 GLFW 类（com.badlogic.gdx.backends.lwjgl3 包内标注
 * COPIED VERBATIM 的文件）。音频缺省走 OpenAL，可以切到 SDL3 自己的音频设备
 * （SDL3ApplicationConfiguration.setAudioApi，0.2.11 起），两条路还能同时开着、一个声音一个声音地选。
 */
public class SDL3Application implements Application {

    final Array<SDL3Window> windows = new Array<>();
    private volatile SDL3Window currentWindow;
    private Lwjgl3Audio audio;
    /** 缺省走的那条路（Gdx.audio 就是它）。 */
    private AudioApi audioApi = AudioApi.OPENAL;
    /** 走 SDL 的那一路；缺省是它、或者有人点名要它的时候才起。 */
    private SdlAudio sdlAudio;
    /** 走 OpenAL 的那一路；同上。 */
    private OpenALLwjgl3Audio openalAudio;
    private Files files;
    private Net net;
    private final ObjectMap<String, Preferences> preferences = new ObjectMap<>();
    private final SDL3Clipboard clipboard = new SDL3Clipboard();
    private final Array<LifecycleListener> lifecycleListeners = new Array<>();
    final Array<Runnable> runnables = new Array<>();
    final Array<Runnable> executedRunnables = new Array<>();
    /**
     * 主循环复用的事件缓冲。分配 SIZEOF+128 余量。实测（LWJGL 3.4.1 / 3.4.3 各一次）：绑定
     * SDL_Event.SIZEOF=128，natives DLL 的 SDL_PollEvent 也恰好写 128 字节（SDL 3.4 的 union 自带
     * Uint8 padding[128]），二者一致。多出的 128 字节只是防御余量：早期 0xc0000374 堆损坏时加的，
     * 当时归因为尺寸偏差，真实根因未确认。
     */
    private final java.nio.ByteBuffer eventBuffer =
            org.lwjgl.system.MemoryUtil.memAlloc(SDL_Event.SIZEOF + 128);
    private final SDL_Event event = SDL_Event.create(org.lwjgl.system.MemoryUtil.memAddress(eventBuffer));
    private final Sdl3Sync sync = new Sdl3Sync();
    private SDL3ApplicationConfiguration config;
    private int logLevel = LOG_INFO;
    private ApplicationLogger applicationLogger = new Lwjgl3ApplicationLogger();
    private volatile boolean running = true;
    private static org.lwjgl.system.Callback glDebugCallback;

    /**
     * resize watch 的回调（{@code SDL_AddEventWatch}）。LWJGL 3.4 里回调对象的 {@code address()} 每调一次
     * 就新建一个 native 闭包，所以地址只取一次存下来，加、删、释放都用它；LWJGL 的闭包登记表会一直
     * 拿着这个回调对象，不会被回收。
     */
    private SDL_EventFilterI resizeWatch;
    private long resizeWatchAddress;
    /** 构造线程 = 主循环线程 = 持有 GL 上下文的线程。resize watch 只在这条线程上出帧。 */
    private final Thread renderThread = Thread.currentThread();
    /** 主循环此刻是否在取事件的调用里面（那些调用会泵系统消息）。只在主线程上读写。 */
    private boolean insideEventPump;
    /** resize watch 正在出帧（重入保护）。只在主线程上读写。 */
    private boolean insideResizeWatch;
    /** resize watch 同步出的帧数。 */
    private long liveResizeFrames;
    /** cleanup 只收一次：主循环抛异常时，init 的 finally 和构造器的 catch 都会走到它。 */
    private boolean cleaned;

    public SDL3Application(ApplicationListener listener) {
        this(listener, new SDL3ApplicationConfiguration());
    }

    public SDL3Application(ApplicationListener listener, SDL3ApplicationConfiguration config) {
        // 加载 libgdx 自身 JNI natives（BufferUtils 等）
        Lwjgl3NativesLoader.load();

        // IME 界面由谁画：必须在 SDL_Init 前设置。缺省 OS（none）：组字文本、候选窗都由系统 / 输入法自己画。
        // Windows 上 SDL 只有在这个值里写了 "composition" 的时候才处理组合消息、才发 TextEditing——
        // 应用要自己画组字中的文本就选 ImeImplementedUi.COMPOSITION（0.2.12 起）。
        SDL3ApplicationConfiguration copied = SDL3ApplicationConfiguration.copy(config);
        org.lwjgl.sdl.SDLHints.SDL_SetHint(org.lwjgl.sdl.SDLHints.SDL_HINT_IME_IMPLEMENTED_UI,
                copied.imeUi.value);

        if (!SDLInit.SDL_Init(SDL_INIT_VIDEO | SDL_INIT_EVENTS)) {
            throw new GdxRuntimeException("SDL_Init failed: " + SDL3Util.getLastError());
        }

        try {
            init(listener, copied);
        } catch (Throwable t) {
            // init 走到自己那个 try 之前抛的（比如建窗口失败）由这里收尾；之后的它自己的 finally 已经收过了。
            // cleanup 里有"只收一次"的保护，不会把同一块 native 内存释放两遍。
            cleanup();
            throw t;
        }
    }

    private void init(ApplicationListener listener, SDL3ApplicationConfiguration config) {
        if (config.title == null) config.title = listener.getClass().getSimpleName();
        this.config = config;

        Gdx.app = this;
        audioApi = resolveAudioApi(config);
        if (config.disableAudio) {
            this.audio = new MockAudio();
        } else {
            this.audio = createAudio(audioApi);
        }
        Gdx.audio = audio;
        this.files = Gdx.files = new Lwjgl3Files();
        this.net = Gdx.net = new Lwjgl3Net(config.maxNetThreads);

        if (config.debug) {
            glDebugCallback = org.lwjgl.opengl.GLUtil.setupDebugMessageCallback(config.debugStream);
        }

        // 拖边框时实时出帧（可选，默认关）：SDL3ApplicationConfiguration.setLiveResizeRendering。
        // 原先这里记着"wndproc 子类化"和 event watch / 消息钩子两条废弃理由，都不对，
        // 现状和更正见 docs/sdl3-vs-glfw.md 第 2、5 节。

        SDL3Window window = createWindow(config, listener, false);
        windows.add(window);
        installResizeWatch(config);
        try {
            loop();
            cleanupWindows();
        } finally {
            cleanup();
        }
    }

    /** 声音走哪条路：系统属性 sdl3.audio 优先于配置；写错了按配置。 */
    private static AudioApi resolveAudioApi(SDL3ApplicationConfiguration config) {
        String override = System.getProperty("sdl3.audio");
        if (override != null && !override.isBlank()) {
            try {
                return AudioApi.valueOf(override.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                System.err.println("[SDL3Application] sdl3.audio=" + override + " 不认识（只认 sdl / openal），按配置的 " + config.audioApi);
            }
        }
        return config.audioApi;
    }

    /** 起缺省的那条路；起不来（原生库不在、没有声卡）就换另一条，再不行就不出声。 */
    private Lwjgl3Audio createAudio(AudioApi api) {
        Lwjgl3Audio made = startAudio(api);
        if (made == null) made = startAudio(api == AudioApi.SDL ? AudioApi.OPENAL : AudioApi.SDL);
        if (made == null) made = new MockAudio();
        return made;
    }

    private Lwjgl3Audio startAudio(AudioApi api) {
        try {
            return api == AudioApi.SDL ? sdlAudio() : openalAudio();
        } catch (Throwable t) {
            log("SDL3Application", "Couldn't initialize " + api + " audio", t);
            return null;
        }
    }

    /** 走 SDL 的那一路（第一次调用才建）。 */
    private synchronized SdlAudio sdlAudio() {
        if (sdlAudio == null) {
            sdlAudio = new SdlAudio(config.audioDeviceSimultaneousSources, config.audioDeviceBufferSize,
                    config.audioDeviceBufferCount);
        }
        return sdlAudio;
    }

    /** 走 OpenAL 的那一路（第一次调用才建；建的时候才加载 OpenAL Soft）。 */
    private synchronized OpenALLwjgl3Audio openalAudio() {
        if (openalAudio == null) {
            openalAudio = new OpenALLwjgl3Audio(config.audioDeviceSimultaneousSources, config.audioDeviceBufferSize,
                    config.audioDeviceBufferCount);
        }
        return openalAudio;
    }

    /** 主循环（对齐官方：每窗口 update → 排空事件 → 全局 runnables → 关闭处理 → idle/sync）。 */
    protected void loop() {
        Array<SDL3Window> closedWindows = new Array<>();
        while (running && windows.size > 0) {
            audio.update();

            boolean haveWindowsRendered = false;
            closedWindows.clear();
            int targetFramerate = -2;
            for (SDL3Window window : windows) {
                if (currentWindow != window) {
                    window.makeCurrent();
                    currentWindow = window;
                }
                if (targetFramerate == -2) targetFramerate = window.getConfig().foregroundFPS;
                synchronized (lifecycleListeners) {
                    haveWindowsRendered |= window.update();
                }
                if (window.shouldClose()) {
                    closedWindows.add(window);
                }
            }

            // 排空 SDL 事件队列并按 windowID 路由
            while (pollEvent()) {
                handleEvent(event);
            }

            boolean shouldRequestRendering;
            synchronized (runnables) {
                shouldRequestRendering = runnables.size > 0;
                executedRunnables.clear();
                executedRunnables.addAll(runnables);
                runnables.clear();
            }
            for (Runnable runnable : executedRunnables) {
                runnable.run();
            }
            if (shouldRequestRendering) {
                // 跟在 runnables 之后，保证 runnable 引起的变化在下一帧渲染可见
                for (SDL3Window window : windows) {
                    if (!window.getGraphics().isContinuousRendering()) window.requestRendering();
                }
            }

            for (SDL3Window closedWindow : closedWindows) {
                if (windows.size == 1) {
                    // 最后一个窗口：先于 ApplicationListener 通知 lifecycle
                    for (int i = lifecycleListeners.size - 1; i >= 0; i--) {
                        LifecycleListener l = lifecycleListeners.get(i);
                        l.pause();
                        l.dispose();
                    }
                    lifecycleListeners.clear();
                }
                // 销毁前先把 GL current 迁移到其他窗口：销毁 thread-current 的
                // context 会挂起/未定义（主循环最后 makeCurrent 的往往是被关的窗口）
                if (currentWindow == closedWindow) {
                    SDL3Window next = null;
                    for (SDL3Window w : windows) {
                        if (w != closedWindow) { next = w; break; }
                    }
                    if (next != null) {
                        next.makeCurrent();
                    } else {
                        SDLVideo.SDL_GL_MakeCurrent(0, 0);
                    }
                    currentWindow = next;
                }
                closedWindow.dispose();
                windows.removeValue(closedWindow, false);
            }

            if (!haveWindowsRendered) {
                // 非连续渲染模式下的空闲等待（事件到达前不空转）
                if (waitEvent()) {
                    handleEvent(event);
                }
            } else if (targetFramerate > 0) {
                sync.sync(targetFramerate);
            }
        }
    }

    /** 取下一个事件。系统消息是在这个调用里面泵的，所以 resize watch 只在这段里出帧。 */
    private boolean pollEvent() {
        insideEventPump = true;
        try {
            return SDLEvents.SDL_PollEvent(event);
        } finally {
            insideEventPump = false;
        }
    }

    /** 等下一个事件（非连续渲染模式的空闲等待）。和 {@link #pollEvent} 一样，只有这段里面 resize watch 出帧。 */
    private boolean waitEvent() {
        insideEventPump = true;
        try {
            return SDLEvents.SDL_WaitEventTimeout(event, 1000 / Math.max(1, config.idleFPS));
        } finally {
            insideEventPump = false;
        }
    }

    /** 事件路由：QUIT 直接退出；WINDOW、KEY、MOUSE、TEXT、DROP 类事件按 windowID 分发。 */
    private void handleEvent(SDL_Event event) {
        int type = event.type();
        if (type == SDL_EVENT_QUIT) {
            running = false;
            return;
        }
        if (type >= SDL_EVENT_WINDOW_FIRST && type <= SDL_EVENT_WINDOW_LAST) {
            SDL3Window window = windowByID(event.window().windowID());
            if (window != null) window.handleWindowEvent(event);
            return;
        }
        // 注意 SDL3 枚举顺序：DROP_FILE(0x1000)/DROP_TEXT(0x1001) 在 DROP_BEGIN(0x1002) 之前
        if (type >= SDL_EVENT_DROP_FILE && type <= SDL_EVENT_DROP_COMPLETE) {
            SDL3Window window = windowByID(event.drop().windowID());
            if (window != null) window.handleDropEvent(event, type == SDL_EVENT_DROP_COMPLETE);
            return;
        }
        switch (type) {
            case SDL_EVENT_KEY_DOWN:
            case SDL_EVENT_KEY_UP:
            case SDL_EVENT_TEXT_INPUT:
            case SDL_EVENT_TEXT_EDITING:
            case SDL_EVENT_MOUSE_MOTION:
            case SDL_EVENT_MOUSE_BUTTON_DOWN:
            case SDL_EVENT_MOUSE_BUTTON_UP:
            case SDL_EVENT_MOUSE_WHEEL: {
                // 所有键鼠/文本事件子结构的 windowID 都在同一 union offset，
                // 统一经 window 子结构视图读取
                SDL3Window window = windowByID(event.window().windowID());
                if (window != null) window.getInput().handleEvent(event);
                break;
            }
            default:
                break;
        }
    }

    private SDL3Window windowByID(int windowID) {
        if (windowID == 0) return currentWindow;
        for (SDL3Window window : windows) {
            if (window.getWindowID() == windowID) return window;
        }
        return currentWindow;
    }

    /** 按 windowID 精确找窗口，找不到就是 null（不像 {@link #windowByID} 那样退到当前窗口）。 */
    private SDL3Window findWindow(int windowID) {
        for (SDL3Window window : windows) {
            if (window.getWindowID() == windowID) return window;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // resize watch：拖边框时实时出帧
    // ------------------------------------------------------------------

    /**
     * 挂 resize watch（{@code setLiveResizeRendering(true)} 或 {@code -Dsdl3.liveResize=true}）。
     *
     * <p>SDL 每入队一个事件都会先调监视器，线程就是触发事件的线程。Windows 的窗口消息全是主线程在
     * 消息泵里处理的——拖边框、拖标题栏的模态循环也发生在那里（主循环正卡着出不来），所以拖动过程中
     * 每来一个缩放消息，监视器里就能直接出一帧。SDL 自己在头文件里也是这么写的：EXPOSED 保证在主线程
     * 上来，就该在监视器里重画。</p>
     */
    private void installResizeWatch(SDL3ApplicationConfiguration config) {
        String override = System.getProperty("sdl3.liveResize");
        boolean enabled = override != null ? Boolean.parseBoolean(override.trim()) : config.liveResizeRendering;
        if (!enabled) return;
        resizeWatch = (userdata, eventPtr) -> onResizeWatch(eventPtr);
        resizeWatchAddress = resizeWatch.address();
        if (SDLEvents.nSDL_AddEventWatch(resizeWatchAddress, 0L)) {
            log("SDL3Application", "resize watch 已挂上：拖边框时实时出帧");
        } else {
            log("SDL3Application", "SDL_AddEventWatch failed, live resize stays off: " + SDL3Util.getLastError());
            removeResizeWatch();
        }
    }

    /** 摘掉监视器并释放它的 native 闭包。只在主线程、主循环之外调。 */
    private void removeResizeWatch() {
        long address = resizeWatchAddress;
        resizeWatchAddress = 0;
        resizeWatch = null;
        if (address == 0) return;
        SDLEvents.nSDL_RemoveEventWatch(address, 0L);
        Callback.free(address);
    }

    /**
     * resize watch 的回调。
     *
     * <p>只在主循环正卡在取事件的调用里时出帧。应用自己调 SDL 改窗口（切全屏、SDL_SetWindowSize……）时
     * 事件也是从这里进来的，但那是在那个调用的栈里推出来的，窗口改到一半，在上面渲染会崩——那种情况
     * 交给主循环随后按老路处理。</p>
     *
     * <p>这里不能做的事：再推一个 SDL 事件、增删监视器。SDL 派发监视器的时候拿着一把不可重入的锁，
     * 同线程再进一次就是死锁。</p>
     */
    private boolean onResizeWatch(long eventPtr) {
        int type = MemoryUtil.memGetInt(eventPtr);   // SDL_Event 的头一个字段就是 type
        if (type != SDL_EVENT_WINDOW_RESIZED && type != SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED
                && type != SDL_EVENT_WINDOW_EXPOSED) {
            return true;
        }
        if (!insideEventPump || insideResizeWatch || Thread.currentThread() != renderThread) return true;
        SDL_Event view = SDL_Event.create(eventPtr);   // 只读视图，指向 SDL 栈上的事件，出了这个回调就失效
        SDL3Window window = findWindow(view.window().windowID());
        if (window == null) return true;
        insideResizeWatch = true;
        try {
            if (window.renderFromResizeWatch(type, view.window().data1(), view.window().data2())) {
                liveResizeFrames++;
            }
        } catch (Throwable t) {
            // 不能让它穿过回调边界：这是从 SDL 的栈上进来的
            log("SDL3Application", "live resize: 出帧时出错", t);
        } finally {
            insideResizeWatch = false;
        }
        return true;
    }

    /**
     * 主循环此刻是否在 SDL 的事件泵里（{@code SDL_PollEvent} / {@code SDL_WaitEventTimeout} 内部）。
     * 应用的 {@code render} / {@code resize} 里看到它是 {@code true}，就说明这一帧是 resize watch 在
     * 拖动过程中同步出的。
     */
    public boolean isInsideEventPump() {
        return insideEventPump;
    }

    /** resize watch 同步出的帧数（主循环卡在事件泵里时出的那些帧）。没开实时出帧时恒为 0。 */
    public long getLiveResizeFrames() {
        return liveResizeFrames;
    }

    protected void cleanupWindows() {
        synchronized (lifecycleListeners) {
            for (LifecycleListener lifecycleListener : lifecycleListeners) {
                lifecycleListener.pause();
                lifecycleListener.dispose();
            }
        }
        for (SDL3Window window : windows) {
            window.dispose();
        }
        windows.clear();
    }

    protected void cleanup() {
        if (cleaned) return;   // 主循环抛异常时这里会被走到两次，SDL_Quit 和释放事件缓冲只能做一遍
        cleaned = true;
        removeResizeWatch();
        audio.dispose();
        // 点名叫起来的另一条路（如果有）也收；要在下面的 SDL_Quit 之前
        disposeAudio(sdlAudio);
        disposeAudio(openalAudio);
        sdlAudio = null;
        openalAudio = null;
        if (glDebugCallback != null) {
            glDebugCallback.free();
            glDebugCallback = null;
        }
        SDLInit.SDL_Quit();
        org.lwjgl.system.MemoryUtil.memFree(eventBuffer);
    }

    // ------------------------------------------------------------------
    // 多窗口 API（对齐官方）
    // ------------------------------------------------------------------

    /** 用给定 listener 与窗口配置创建额外窗口（延迟到主循环执行，GL 上下文与主窗口共享）。 */
    public SDL3Window newWindow(ApplicationListener listener, SDL3WindowConfiguration config) {
        SDL3ApplicationConfiguration appConfig = SDL3ApplicationConfiguration.copy(this.config);
        appConfig.setWindowConfiguration(config);
        if (appConfig.title == null) appConfig.title = listener.getClass().getSimpleName();
        return createWindow(appConfig, listener, true);
    }

    private SDL3Window createWindow(final SDL3ApplicationConfiguration config, final ApplicationListener listener,
                                    final boolean shared) {
        final SDL3Window window = new SDL3Window(listener, lifecycleListeners, config, this);
        if (!shared) {
            // 主窗口立即创建
            createWindowNow(window, config, false);
        } else {
            // 附加窗口延迟创建，避免 GL 上下文问题
            postRunnable(() -> {
                createWindowNow(window, config, true);
                windows.add(window);
            });
        }
        return window;
    }

    private void createWindowNow(SDL3Window window, SDL3ApplicationConfiguration config, boolean shared) {
        long[] handles = createSdlWindow(config, shared);
        window.create(handles[0], handles[1]);
        window.setVisible(config.initialVisible);

        // 首两帧用初始背景色清屏，避免首帧闪烁
        for (int i = 0; i < 2; i++) {
            window.makeCurrent();
            window.getGraphics().getGL20().glClearColor(config.initialBackgroundColor.r,
                    config.initialBackgroundColor.g, config.initialBackgroundColor.b,
                    config.initialBackgroundColor.a);
            window.getGraphics().getGL20().glClear(com.badlogic.gdx.graphics.GL20.GL_COLOR_BUFFER_BIT);
            SDLVideo.SDL_GL_SwapWindow(window.getWindowHandle());
        }

        if (config.windowIconPaths != null && config.windowIconFileType != null) {
            try {
                com.badlogic.gdx.graphics.Pixmap[] pixmaps =
                        new com.badlogic.gdx.graphics.Pixmap[config.windowIconPaths.length];
                for (int i = 0; i < pixmaps.length; i++) {
                    pixmaps[i] = new com.badlogic.gdx.graphics.Pixmap(Gdx.files
                            .getFileHandle(config.windowIconPaths[i], config.windowIconFileType));
                }
                boolean iconOk = window.setIcon(pixmaps);
                for (com.badlogic.gdx.graphics.Pixmap pixmap : pixmaps) pixmap.dispose();
                log("SDL3Application", "Window icon set: " + iconOk);
            } catch (Throwable t) {
                log("SDL3Application", "Couldn't set window icon", t);
            }
        }

        if (currentWindow != null) {
            // 创建过程切换了 GL 上下文，恢复不变量：currentWindow 持有当前上下文
            currentWindow.makeCurrent();
        } else {
            currentWindow = window;
        }
    }

    /** 创建 SDL 窗口与 GL 上下文（GL 属性协商对齐官方 createGlfwWindow）。 */
    private long[] createSdlWindow(SDL3ApplicationConfiguration config, boolean shared) {
        // GL framebuffer 属性
        SDL_GL_SetAttribute(SDL_GL_RED_SIZE, config.r);
        SDL_GL_SetAttribute(SDL_GL_GREEN_SIZE, config.g);
        SDL_GL_SetAttribute(SDL_GL_BLUE_SIZE, config.b);
        SDL_GL_SetAttribute(SDL_GL_ALPHA_SIZE, config.a);
        SDL_GL_SetAttribute(SDL_GL_DEPTH_SIZE, config.depth);
        SDL_GL_SetAttribute(SDL_GL_STENCIL_SIZE, config.stencil);
        SDL_GL_SetAttribute(SDL_GL_DOUBLEBUFFER, 1);
        if (config.samples > 0) {
            SDL_GL_SetAttribute(SDL_GL_MULTISAMPLEBUFFERS, 1);
            SDL_GL_SetAttribute(SDL_GL_MULTISAMPLESAMPLES, config.samples);
        }
        // GL30+ core profile 版本协商（GL20 = 最高兼容上下文，不指定版本）
        switch (config.glEmulation) {
            case GL30:
            case GL31:
            case GL32:
                SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, config.gl30ContextMajorVersion);
                SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, config.gl30ContextMinorVersion);
                SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
                // forward compatible（macOS 上 GL3+ core 必需，对齐官方 GLFW hint）
                SDL_GL_SetAttribute(org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_FLAGS,
                        org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_FORWARD_COMPATIBLE_FLAG);
                break;
            default:
                break;
        }
        if (shared) {
            SDL_GL_SetAttribute(SDL_GL_SHARE_WITH_CURRENT_CONTEXT, 1);
        }

        // 窗口 flags
        long flags = SDL_WINDOW_OPENGL | SDL_WINDOW_HIDDEN;
        if (config.windowResizable) flags |= SDL_WINDOW_RESIZABLE;
        if (!config.windowDecorated) flags |= SDL_WINDOW_BORDERLESS;
        if (config.windowMaximized) flags |= SDL_WINDOW_MAXIMIZED;
        if (config.transparentFramebuffer) flags |= SDL_WINDOW_TRANSPARENT;

        long windowHandle = SDLVideo.SDL_CreateWindow(config.title == null ? "" : config.title,
                config.windowWidth, config.windowHeight, flags);
        if (windowHandle == 0) {
            throw new GdxRuntimeException("SDL_CreateWindow failed: " + SDL3Util.getLastError());
        }
        int x = config.windowX < 0 ? SDL_WINDOWPOS_CENTERED : config.windowX;
        int y = config.windowY < 0 ? SDL_WINDOWPOS_CENTERED : config.windowY;
        SDLVideo.SDL_SetWindowPosition(windowHandle, x, y);
        if (config.windowMinWidth > -1 || config.windowMinHeight > -1) {
            SDLVideo.SDL_SetWindowMinimumSize(windowHandle,
                    Math.max(0, config.windowMinWidth), Math.max(0, config.windowMinHeight));
        }
        if (config.windowMaxWidth > -1 || config.windowMaxHeight > -1) {
            SDLVideo.SDL_SetWindowMaximumSize(windowHandle,
                    Math.max(0, config.windowMaxWidth), Math.max(0, config.windowMaxHeight));
        }

        long glContext = SDLVideo.SDL_GL_CreateContext(windowHandle);
        if (shared) {
            SDL_GL_SetAttribute(SDL_GL_SHARE_WITH_CURRENT_CONTEXT, 0);
        }
        if (glContext == 0) {
            SDLVideo.SDL_DestroyWindow(windowHandle);
            throw new GdxRuntimeException("SDL_GL_CreateContext failed: " + SDL3Util.getLastError());
        }
        if (!SDLVideo.SDL_GL_MakeCurrent(windowHandle, glContext)) {
            throw new GdxRuntimeException("SDL_GL_MakeCurrent failed: " + SDL3Util.getLastError());
        }
        SDLVideo.SDL_GL_SetSwapInterval(config.vSyncEnabled ? 1 : 0);

        // LWJGL GL 绑定（共享上下文的函数表一致，幂等刷新）
        GL.createCapabilities();

        if (config.fullscreenMode != null) {
            SDLVideo.SDL_SetWindowFullscreenMode(windowHandle, config.fullscreenMode.ownedMode);
            SDLVideo.SDL_SetWindowFullscreen(windowHandle, true);
        } else if (config.fullscreenDesktop) {
            SDLVideo.SDL_SetWindowFullscreen(windowHandle, true);
        }

        return new long[]{windowHandle, glContext};
    }

    /** 当前所有窗口。 */
    public Array<SDL3Window> getWindows() {
        return windows;
    }

    /** 当前持有 GL 上下文的窗口（包内：resize 同步渲染时切换/恢复上下文用）。 */
    SDL3Window getCurrentWindow() {
        return currentWindow;
    }

    // ------------------------------------------------------------------
    // Application 接口
    // ------------------------------------------------------------------

    @Override
    public ApplicationListener getApplicationListener() {
        return currentWindow.getListener();
    }

    @Override
    public SDL3Graphics getGraphics() {
        return currentWindow.getGraphics();
    }

    @Override
    public Audio getAudio() {
        return audio;
    }

    /**
     * 按名字要一条路。缺省的那条就是 {@code Gdx.audio}；另一条第一次要的时候才起（走 OpenAL 的那条这时候才加载
     * OpenAL Soft）。{@code disableAudio(true)} 把声音关了的时候，要哪条都是那个不出声的。
     *
     * <pre>{@code
     * SdlAudio sdl = (SdlAudio) ((SDL3Application) Gdx.app).getAudio(AudioApi.SDL);   // 缺省走 OpenAL 的时候要 SDL 的入口
     * }</pre>
     */
    public Audio getAudio(AudioApi api) {
        if (config.disableAudio) return audio;
        if (api == null || api == audioApi) return audio;
        return api == AudioApi.SDL ? sdlAudio() : openalAudio();
    }

    private static void disposeAudio(Lwjgl3Audio made) {
        if (made != null) made.dispose();
    }

    @Override
    public SDL3Input getInput() {
        return currentWindow.getInput();
    }

    @Override
    public Files getFiles() {
        return files;
    }

    @Override
    public Net getNet() {
        return net;
    }

    @Override
    public void log(String tag, String message) {
        if (logLevel >= LOG_INFO) {
            applicationLogger.log(tag, message);
        }
    }

    @Override
    public void log(String tag, String message, Throwable exception) {
        if (logLevel >= LOG_INFO) {
            applicationLogger.log(tag, message, exception);
        }
    }

    @Override
    public void error(String tag, String message) {
        if (logLevel >= LOG_ERROR) {
            applicationLogger.error(tag, message);
        }
    }

    @Override
    public void error(String tag, String message, Throwable exception) {
        if (logLevel >= LOG_ERROR) {
            applicationLogger.error(tag, message, exception);
        }
    }

    @Override
    public void debug(String tag, String message) {
        if (logLevel >= LOG_DEBUG) {
            applicationLogger.debug(tag, message);
        }
    }

    @Override
    public void debug(String tag, String message, Throwable exception) {
        if (logLevel >= LOG_DEBUG) {
            applicationLogger.debug(tag, message, exception);
        }
    }

    @Override
    public void setLogLevel(int logLevel) {
        this.logLevel = logLevel;
    }

    @Override
    public int getLogLevel() {
        return logLevel;
    }

    @Override
    public void setApplicationLogger(ApplicationLogger applicationLogger) {
        this.applicationLogger = applicationLogger;
    }

    @Override
    public ApplicationLogger getApplicationLogger() {
        return applicationLogger;
    }

    @Override
    public ApplicationType getType() {
        return ApplicationType.Desktop;
    }

    @Override
    public int getVersion() {
        return 0;
    }

    @Override
    public long getJavaHeap() {
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    @Override
    public long getNativeHeap() {
        return getJavaHeap();
    }

    @Override
    public Preferences getPreferences(String name) {
        if (preferences.containsKey(name)) {
            return preferences.get(name);
        }
        Preferences prefs = new Lwjgl3Preferences(new Lwjgl3FileHandle(
                new File(config.preferencesDirectory, name), config.preferencesFileType));
        preferences.put(name, prefs);
        return prefs;
    }

    @Override
    public SDL3Clipboard getClipboard() {
        return clipboard;
    }

    @Override
    public void postRunnable(Runnable runnable) {
        synchronized (runnables) {
            runnables.add(runnable);
        }
    }

    @Override
    public void exit() {
        running = false;
    }

    @Override
    public void addLifecycleListener(LifecycleListener listener) {
        synchronized (lifecycleListeners) {
            lifecycleListeners.add(listener);
        }
    }

    @Override
    public void removeLifecycleListener(LifecycleListener listener) {
        synchronized (lifecycleListeners) {
            lifecycleListeners.removeValue(listener, true);
        }
    }
}
