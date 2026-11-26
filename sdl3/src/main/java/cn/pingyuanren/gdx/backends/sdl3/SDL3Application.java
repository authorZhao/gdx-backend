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
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.GdxRuntimeException;
import com.badlogic.gdx.utils.ObjectMap;
import org.lwjgl.opengl.GL;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLVideo;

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
 * COPIED VERBATIM 的文件）。
 */
public class SDL3Application implements Application {

    final Array<SDL3Window> windows = new Array<>();
    private volatile SDL3Window currentWindow;
    private Lwjgl3Audio audio;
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

    public SDL3Application(ApplicationListener listener) {
        this(listener, new SDL3ApplicationConfiguration());
    }

    public SDL3Application(ApplicationListener listener, SDL3ApplicationConfiguration config) {
        // 加载 libgdx 自身 JNI natives（BufferUtils 等）
        Lwjgl3NativesLoader.load();

        // IME 界面实现方式：必须在 SDL_Init 前设置。
        // 默认 OS（系统原生，Windows 上与 GLFW 后端一致的微软拼音体验）；
        // SDL 默认行为是自绘/隐藏原生 UI，会让输入法观感"不原生"。
        SDL3ApplicationConfiguration copied = SDL3ApplicationConfiguration.copy(config);
        org.lwjgl.sdl.SDLHints.SDL_SetHint(org.lwjgl.sdl.SDLHints.SDL_HINT_IME_IMPLEMENTED_UI,
                copied.imeUi.value);

        if (!SDLInit.SDL_Init(SDL_INIT_VIDEO | SDL_INIT_EVENTS)) {
            throw new GdxRuntimeException("SDL_Init failed: " + SDL3Util.getLastError());
        }

        try {
            init(listener, copied);
        } catch (Throwable t) {
            SDLInit.SDL_Quit();
            org.lwjgl.system.MemoryUtil.memFree(eventBuffer);
            throw t;
        }
    }

    private void init(ApplicationListener listener, SDL3ApplicationConfiguration config) {
        if (config.title == null) config.title = listener.getClass().getSimpleName();
        this.config = config;

        Gdx.app = this;
        if (!config.disableAudio) {
            try {
                this.audio = new OpenALLwjgl3Audio(config.audioDeviceSimultaneousSources,
                        config.audioDeviceBufferSize, config.audioDeviceBufferCount);
            } catch (Throwable t) {
                log("SDL3Application", "Couldn't initialize audio, disabling audio", t);
                this.audio = new MockAudio();
            }
        } else {
            this.audio = new MockAudio();
        }
        Gdx.audio = audio;
        this.files = Gdx.files = new Lwjgl3Files();
        this.net = Gdx.net = new Lwjgl3Net(config.maxNetThreads);

        if (config.debug) {
            glDebugCallback = org.lwjgl.opengl.GLUtil.setupDebugMessageCallback(config.debugStream);
        }

        // 注：拖动 resize 的实时渲染已改为窗口 wndproc 子类化（SDL3Window.create 内，
        // FFM 直调 user32 SetWindowLongPtrW/CallWindowProcW）。此前两版方案废弃原因：
        // ① SDL event watch——SDL 内部 display 线程的 upcall 会崩；
        // ② SDL 消息钩子——拖动模态循环由 Windows 自行 DispatchMessage，绕过 SDL 泵，
        //    钩子根本不在拖动路径上（且全屏场景消息栈渲染在 NVIDIA 上崩）。

        SDL3Window window = createWindow(config, listener, false);
        windows.add(window);
        try {
            loop();
            cleanupWindows();
        } finally {
            cleanup();
        }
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
            while (SDLEvents.SDL_PollEvent(event)) {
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
                if (SDLEvents.SDL_WaitEventTimeout(event, 1000 / Math.max(1, config.idleFPS))) {
                    handleEvent(event);
                }
            } else if (targetFramerate > 0) {
                sync.sync(targetFramerate);
            }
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

    /** 按原生窗口句柄查找（Windows 消息钩子用）。 */
    SDL3Window windowByHandle(long hwnd) {
        if (hwnd == 0) return null;
        for (SDL3Window window : windows) {
            if (window.getWindowHandle() == hwnd) return window;
        }
        return null;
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
        audio.dispose();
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
