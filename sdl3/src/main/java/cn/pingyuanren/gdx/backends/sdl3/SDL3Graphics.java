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
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.GL31;
import com.badlogic.gdx.graphics.GL32;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Cursor;
import com.badlogic.gdx.graphics.glutils.GLVersion;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3GL20;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3GL30;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3GL31;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3GL32;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_Rect;
import org.lwjgl.sdl.SDLVideo;

import java.nio.IntBuffer;
import java.util.HashSet;
import java.util.Set;

import static org.lwjgl.opengl.GL11.GL_RENDERER;
import static org.lwjgl.opengl.GL11.GL_VENDOR;
import static org.lwjgl.opengl.GL11.GL_VERSION;
import static org.lwjgl.opengl.GL11.glGetString;
import static org.lwjgl.sdl.SDLVideo.*;

/** {@link Graphics} 的 SDL3 实现（结构对齐官方 {@code Lwjgl3Graphics}，Apache 2.0, See AUTHORS）。 */
public class SDL3Graphics implements Graphics {

    private final SDL3Window window;

    private GL20 gl20;
    private GL30 gl30;
    private GL31 gl31;
    private GL32 gl32;
    private GLVersion glVersion;
    private BufferFormat bufferFormat;
    private Set<String> extensions;
    private boolean resetDeltaTime;

    // 逻辑尺寸（窗口坐标）与帧缓冲尺寸（像素）双轨
    private int logicalWidth, logicalHeight;
    private int backBufferWidth, backBufferHeight;

    // 帧计时
    private long lastFrameTime = -1;
    private float deltaTime;
    private long frameId;
    private int fps;
    private int frames;
    private long frameCounterStart;

    // 渲染模式
    private boolean continuousRendering = true;
    private boolean requestRendering;

    /**
     * 当前应用的全屏模式（强引用）：SDL3 内部会持有/复用传入的 SDL_DisplayMode 数据，
     * 阻止其 ownedMode（LWJGL 堆内存）被 GC Cleaner 释放造成悬垂指针（堆损坏 fastfail）
     */
    private SDL3DisplayMode appliedFullscreenMode;

    @SuppressWarnings("deprecation")
    SDL3Graphics(SDL3Window window) {
        this.window = window;
        updateFramebufferInfo();

        SDL3ApplicationConfiguration config = window.getConfig();
        switch (config.glEmulation) {
            case GL32:
                gl20 = gl30 = gl31 = gl32 = new Lwjgl3GL32();
                break;
            case GL31:
                gl20 = gl30 = gl31 = new Lwjgl3GL31();
                break;
            case GL30:
                gl20 = gl30 = new Lwjgl3GL30();
                break;
            case GL20:
            default:
                gl20 = new Lwjgl3GL20();
                gl30 = null;
                gl31 = null;
                gl32 = null;
                break;
        }
        initiateGL();
    }

    private void initiateGL() {
        String versionString = gl20.glGetString(GL_VERSION);
        String vendorString = gl20.glGetString(GL_VENDOR);
        String rendererString = gl20.glGetString(GL_RENDERER);
        glVersion = new GLVersion(Application.ApplicationType.Desktop, versionString, vendorString, rendererString);
        if (supportsCubeMapSeamless()) {
            enableCubeMapSeamless(true);
        }
    }

    /** @return 是否支持 cubemap seamless。 */
    public boolean supportsCubeMapSeamless() {
        return glVersion.isVersionEqualToOrHigher(3, 2) || supportsExtension("GL_ARB_seamless_cube_map");
    }

    /** 开/关 cubemap seamless（支持时默认开启）。 */
    public void enableCubeMapSeamless(boolean enable) {
        if (enable) {
            gl20.glEnable(org.lwjgl.opengl.GL32.GL_TEXTURE_CUBE_MAP_SEAMLESS);
        } else {
            gl20.glDisable(org.lwjgl.opengl.GL32.GL_TEXTURE_CUBE_MAP_SEAMLESS);
        }
    }

    public SDL3Window getWindow() {
        return window;
    }

    void updateFramebufferInfo() {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            if (SDL_GetWindowSizeInPixels(window.getWindowHandle(), w, h)) {
                backBufferWidth = w.get(0);
                backBufferHeight = h.get(0);
            }
            if (SDL_GetWindowSize(window.getWindowHandle(), w, h)) {
                logicalWidth = w.get(0);
                logicalHeight = h.get(0);
            }
        }
        SDL3ApplicationConfiguration config = window.getConfig();
        bufferFormat = new BufferFormat(config.r, config.g, config.b, config.a, config.depth, config.stencil,
                config.samples, false);
    }

    void update() {
        long time = System.nanoTime();
        if (lastFrameTime == -1 || lastFrameTime > time) lastFrameTime = time;
        if (resetDeltaTime) {
            resetDeltaTime = false;
            deltaTime = 0;
        } else {
            deltaTime = (time - lastFrameTime) / 1000000000.0f;
        }
        lastFrameTime = time;

        if (time - frameCounterStart >= 1000000000L) {
            fps = frames;
            frames = 0;
            frameCounterStart = time;
        }
        frames++;
        frameId++;
    }

    /** 暂停恢复后重置 deltaTime（避免巨大跳变）。 */
    void resetDeltaTime() {
        resetDeltaTime = true;
    }

    // ------------------------------------------------------------------
    // GL
    // ------------------------------------------------------------------

    @Override
    public boolean isGL30Available() {
        return gl30 != null;
    }

    @Override
    public boolean isGL31Available() {
        return gl31 != null;
    }

    @Override
    public boolean isGL32Available() {
        return gl32 != null;
    }

    @Override
    public GL20 getGL20() {
        return gl20;
    }

    @Override
    public GL30 getGL30() {
        return gl30;
    }

    @Override
    public GL31 getGL31() {
        return gl31;
    }

    @Override
    public GL32 getGL32() {
        return gl32;
    }

    @Override
    public void setGL20(GL20 gl20) {
        this.gl20 = gl20;
    }

    @Override
    public void setGL30(GL30 gl30) {
        this.gl30 = gl30;
    }

    @Override
    public void setGL31(GL31 gl31) {
        this.gl31 = gl31;
    }

    @Override
    public void setGL32(GL32 gl32) {
        this.gl32 = gl32;
    }

    // ------------------------------------------------------------------
    // 尺寸/帧率
    // ------------------------------------------------------------------

    @Override
    public int getWidth() {
        return backBufferWidth;
    }

    @Override
    public int getHeight() {
        return backBufferHeight;
    }

    @Override
    public int getBackBufferWidth() {
        return backBufferWidth;
    }

    @Override
    public int getBackBufferHeight() {
        return backBufferHeight;
    }

    /** 窗口逻辑宽度（HiDPI 下与帧缓冲像素宽度不同）。 */
    public int getLogicalWidth() {
        return logicalWidth;
    }

    /** 窗口逻辑高度。 */
    public int getLogicalHeight() {
        return logicalHeight;
    }

    @Override
    public float getBackBufferScale() {
        return logicalWidth == 0 ? 1f : backBufferWidth / (float) logicalWidth;
    }

    @Override
    public int getSafeInsetLeft() {
        return 0;
    }

    @Override
    public int getSafeInsetTop() {
        return 0;
    }

    @Override
    public int getSafeInsetBottom() {
        return 0;
    }

    @Override
    public int getSafeInsetRight() {
        return 0;
    }

    @Override
    public long getFrameId() {
        return frameId;
    }

    @Override
    public float getDeltaTime() {
        return deltaTime;
    }

    @Override
    public float getRawDeltaTime() {
        return deltaTime;
    }

    @Override
    public int getFramesPerSecond() {
        return fps;
    }

    @Override
    public GraphicsType getType() {
        return GraphicsType.LWJGL3;
    }

    @Override
    public GLVersion getGLVersion() {
        return glVersion;
    }

    @Override
    public float getPpiX() {
        return 96f * getDensity();
    }

    @Override
    public float getPpiY() {
        return 96f * getDensity();
    }

    @Override
    public float getPpcX() {
        return getPpiX() / 2.54f;
    }

    @Override
    public float getPpcY() {
        return getPpiY() / 2.54f;
    }

    @Override
    public float getDensity() {
        float scale = SDL_GetWindowDisplayScale(window.getWindowHandle());
        return scale <= 0f ? 1f : scale;
    }

    // ------------------------------------------------------------------
    // 显示器/显示模式
    // ------------------------------------------------------------------

    @Override
    public boolean supportsDisplayModeChange() {
        return true;
    }

    @Override
    public Monitor getPrimaryMonitor() {
        return toMonitor(SDL_GetPrimaryDisplay());
    }

    @Override
    public Monitor getMonitor() {
        return toMonitor(SDLVideo.SDL_GetDisplayForWindow(window.getWindowHandle()));
    }

    @Override
    public Monitor[] getMonitors() {
        IntBuffer displayIDs = SDL_GetDisplays();
        if (displayIDs == null) return new Monitor[0];
        Monitor[] monitors = new Monitor[displayIDs.remaining()];
        for (int i = 0; i < monitors.length; i++) {
            monitors[i] = toMonitor(displayIDs.get(i));
        }
        return monitors;
    }

    private SDL3Monitor toMonitor(int displayID) {
        String name = SDL_GetDisplayName(displayID);
        int x = 0, y = 0;
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            SDL_Rect bounds = SDL_Rect.calloc(stack);
            if (SDL_GetDisplayBounds(displayID, bounds)) {
                x = bounds.x();
                y = bounds.y();
            }
        }
        return new SDL3Monitor(displayID, x, y, name == null ? "Display " + displayID : name);
    }

    @Override
    public DisplayMode[] getDisplayModes() {
        return getDisplayModes(getPrimaryMonitor());
    }

    @Override
    public DisplayMode[] getDisplayModes(Monitor monitor) {
        int displayID = ((SDL3Monitor) monitor).displayID;
        PointerBuffer modes = SDL_GetFullscreenDisplayModes(displayID);
        if (modes == null) return new DisplayMode[0];
        DisplayMode[] result = new DisplayMode[modes.remaining()];
        for (int i = 0; i < result.length; i++) {
            result[i] = toDisplayMode(modes.get(i), (SDL3Monitor) monitor);
        }
        return result;
    }

    @Override
    public DisplayMode getDisplayMode() {
        return getDisplayMode(getPrimaryMonitor());
    }

    @Override
    public DisplayMode getDisplayMode(Monitor monitor) {
        SDL_DisplayMode mode = SDL_GetDesktopDisplayMode(((SDL3Monitor) monitor).displayID);
        if (mode == null) return null;
        return toDisplayMode(mode.address(), (SDL3Monitor) monitor);
    }

    private SDL3DisplayMode toDisplayMode(long nativeMode, SDL3Monitor monitor) {
        SDL_DisplayMode mode = SDL_DisplayMode.create(nativeMode);
        int refresh = Math.round(mode.refresh_rate());
        return new SDL3DisplayMode(nativeMode, mode.w(), mode.h(), refresh, 32, monitor);
    }

    @Override
    public boolean setFullscreenMode(DisplayMode displayMode) {
        if (!(displayMode instanceof SDL3DisplayMode)) return false;
        window.setWatchSuppressed(true);
        try {
            // 二分实验开关：-Dsdl3.fs=desktop 只走桌面全屏（默认 exclusive 走独占模式）
            boolean desktopOnly = "desktop".equalsIgnoreCase(System.getProperty("sdl3.fs"));
            if (!desktopOnly) {
                this.appliedFullscreenMode = (SDL3DisplayMode) displayMode; // 强引用防 GC
                SDL_SetWindowFullscreenMode(window.getWindowHandle(),
                        ((SDL3DisplayMode) displayMode).ownedMode);
            }
            if (!SDL_SetWindowFullscreen(window.getWindowHandle(), true)) {
                System.err.println("setFullscreenMode failed: " + SDL3Util.getLastError());
                return false;
            }
            // 等转换完成事件，期间不出帧（对齐 GLFW 的同步语义）。Windows 上这个事件是 SDL_SetWindowFullscreen
            // 在调用线程上自己发的；别的一些平台才是异步的，所以这里统一等一下。
            waitForFullscreenEvent(org.lwjgl.sdl.SDLEvents.SDL_EVENT_WINDOW_ENTER_FULLSCREEN, 500);
        } finally {
            window.setWatchSuppressed(false);
        }
        updateFramebufferInfo();
        return true;
    }

    /**
     * 游戏式全屏（borderless fullscreen）：无边框铺满当前显示器，不改显示模式、
     * 切换瞬时无黑屏（区别于 {@link #setFullscreenMode} 的独占全屏）。
     *
     * @return 是否成功 */
    public boolean setFullscreenDesktop(boolean fullscreen) {
        window.setWatchSuppressed(true);
        try {
            if (!SDL_SetWindowFullscreen(window.getWindowHandle(), fullscreen)) {
                System.err.println("setFullscreenDesktop failed: " + SDL3Util.getLastError());
                return false;
            }
            waitForFullscreenEvent(fullscreen
                    ? org.lwjgl.sdl.SDLEvents.SDL_EVENT_WINDOW_ENTER_FULLSCREEN
                    : org.lwjgl.sdl.SDLEvents.SDL_EVENT_WINDOW_LEAVE_FULLSCREEN, 500);
        } finally {
            window.setWatchSuppressed(false);
        }
        updateFramebufferInfo();
        return true;
    }

    @Override
    public boolean setWindowedMode(int width, int height) {
        window.setWatchSuppressed(true);
        try {
            if (!SDL_SetWindowFullscreen(window.getWindowHandle(), false)) {
                System.err.println("setWindowedMode failed: " + SDL3Util.getLastError());
                return false;
            }
            waitForFullscreenEvent(org.lwjgl.sdl.SDLEvents.SDL_EVENT_WINDOW_LEAVE_FULLSCREEN, 500);
            if (!SDL_SetWindowSize(window.getWindowHandle(), width, height)) {
                System.err.println("setWindowedMode failed: " + SDL3Util.getLastError());
                return false;
            }
        } finally {
            window.setWatchSuppressed(false);
        }
        updateFramebufferInfo();
        return true;
    }

    /**
     * 等全屏转换完成（ENTER/LEAVE_FULLSCREEN 事件）。期间泵并丢弃其他事件——与 GLFW 阻塞式全屏切换
     * 的用户语义一致。转换是在 SDL_SetWindowFullscreen 自己的调用栈里做的，窗口改到一半，所以前后有
     * setWatchSuppressed 包着，resize watch 不在这段里出帧；出帧一律等这个调用返回之后。
     */
    private void waitForFullscreenEvent(int doneEventType, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        // 同主循环 event：+128 防御余量（实测绑定 SIZEOF=128=DLL 写入量）
        java.nio.ByteBuffer evBuffer = org.lwjgl.system.MemoryUtil.memAlloc(SDL_Event.SIZEOF + 128);
        SDL_Event ev = SDL_Event.create(org.lwjgl.system.MemoryUtil.memAddress(evBuffer));
        try {
            int windowID = window.getWindowID();
            while (System.currentTimeMillis() < deadline) {
                org.lwjgl.sdl.SDLEvents.SDL_PumpEvents();
                while (org.lwjgl.sdl.SDLEvents.SDL_PollEvent(ev)) {
                    if (ev.type() == doneEventType && ev.window().windowID() == windowID) {
                        return;
                    }
                    // 转换期间其余事件丢弃（RESIZED 的 framebuffer 更新在收尾统一做）
                }
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(evBuffer);
        }
    }

    // ------------------------------------------------------------------
    // 窗口属性
    // ------------------------------------------------------------------

    @Override
    public void setTitle(String title) {
        window.setTitle(title);
    }

    /** 窗口置顶 / 取消置顶：压在别的窗口上面。 */
    public void setAlwaysOnTop(boolean onTop) {
        window.setAlwaysOnTop(onTop);
    }

    /** 现在是不是置顶。 */
    public boolean isAlwaysOnTop() {
        return window.isAlwaysOnTop();
    }

    /**
     * 系统现在的外观是深色还是浅色（{@code SDL_GetSystemTheme}）：0 = 认不出来，1 = 浅色，2 = 深色
     * （SDL_system_theme.h 的 SDL_SYSTEM_THEME_UNKNOWN / LIGHT / DARK）。Windows 的"选择模式"、macOS 的"外观"。
     * 系统切了以后 SDL 会发 {@code SDL_EVENT_SYSTEM_THEME_CHANGED}；要跟着变，隔一阵问一次就行。
     */
    public int getSystemTheme() {
        return SDL_GetSystemTheme();
    }

    @Override
    public void setUndecorated(boolean undecorated) {
        SDL_SetWindowBordered(window.getWindowHandle(), !undecorated);
    }

    @Override
    public void setResizable(boolean resizable) {
        SDL_SetWindowResizable(window.getWindowHandle(), resizable);
    }

    @Override
    public void setVSync(boolean vsync) {
        window.makeCurrent(); // vsync 是 per-context 的
        SDL_GL_SetSwapInterval(vsync ? 1 : 0);
        window.getConfig().vSyncEnabled = vsync;
    }

    @Override
    public void setForegroundFPS(int fps) {
        window.getConfig().foregroundFPS = fps;
    }

    public int getForegroundFPS() {
        return window.getConfig().foregroundFPS;
    }

    @Override
    public BufferFormat getBufferFormat() {
        return bufferFormat;
    }

    @Override
    public boolean supportsExtension(String extension) {
        if (extensions == null) {
            extensions = new HashSet<>();
            try {
                int count = org.lwjgl.opengl.GL33.glGetInteger(org.lwjgl.opengl.GL43.GL_NUM_EXTENSIONS);
                for (int i = 0; i < count; i++) {
                    String ext = org.lwjgl.opengl.GL33.glGetStringi(org.lwjgl.opengl.GL20.GL_EXTENSIONS, i);
                    if (ext != null) extensions.add(ext);
                }
            } catch (Throwable ignored) {
                // GL3 以下无 glGetStringi
            }
        }
        return extensions.contains(extension);
    }

    @Override
    public void setContinuousRendering(boolean isContinuous) {
        this.continuousRendering = isContinuous;
    }

    @Override
    public boolean isContinuousRendering() {
        return continuousRendering;
    }

    @Override
    public void requestRendering() {
        synchronized (this) {
            this.requestRendering = true;
        }
    }

    boolean consumeRequestRendering() {
        synchronized (this) {
            boolean r = requestRendering && !window.isIconified();
            requestRendering = false;
            return r;
        }
    }

    @Override
    public boolean isFullscreen() {
        long flags = SDL_GetWindowFlags(window.getWindowHandle());
        return (flags & SDL_WINDOW_FULLSCREEN) != 0;
    }

    @Override
    public Cursor newCursor(Pixmap pixmap, int xHotspot, int yHotspot) {
        return SDL3Cursor.pixmapCursor(pixmap, xHotspot, yHotspot);
    }

    @Override
    public void setCursor(Cursor cursor) {
        window.getInput().setCursor(cursor);
    }

    @Override
    public void setSystemCursor(Cursor.SystemCursor systemCursor) {
        window.getInput().setSystemCursor(systemCursor);
    }

    void dispose() {
        // 现无 per-graphics 原生资源
    }

    // ------------------------------------------------------------------
    // 实现类
    // ------------------------------------------------------------------

    public static class SDL3Monitor extends Monitor {
        final int displayID;

        public SDL3Monitor(int displayID, int virtualX, int virtualY, String name) {
            super(virtualX, virtualY, name);
            this.displayID = displayID;
        }

        public int getDisplayID() {
            return displayID;
        }
    }

    public static class SDL3DisplayMode extends DisplayMode {
        /** 拥有独立的 native SDL_DisplayMode 拷贝（防源头 struct 被 GC/失效导致悬垂指针） */
        final org.lwjgl.sdl.SDL_DisplayMode ownedMode;

        public SDL3DisplayMode(long srcMode, int width, int height, int refreshRate, int bitsPerPixel) {
            this(srcMode, width, height, refreshRate, bitsPerPixel, null);
        }

        public SDL3DisplayMode(long srcMode, int width, int height, int refreshRate, int bitsPerPixel,
                               SDL3Monitor monitor) {
            super(width, height, refreshRate, bitsPerPixel);
            this.ownedMode = org.lwjgl.sdl.SDL_DisplayMode.calloc();
            org.lwjgl.system.MemoryUtil.memCopy(srcMode, ownedMode.address(),
                    org.lwjgl.sdl.SDL_DisplayMode.SIZEOF);
        }

        public long getNativeMode() {
            return ownedMode.address();
        }
    }
}
