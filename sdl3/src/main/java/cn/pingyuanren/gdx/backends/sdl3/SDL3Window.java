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

import com.badlogic.gdx.ApplicationListener;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.LifecycleListener;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.GdxRuntimeException;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_Surface;
import org.lwjgl.sdl.SDLSurface;
import org.lwjgl.sdl.SDLPixels;

import static org.lwjgl.sdl.SDLEvents.*;
import static org.lwjgl.sdl.SDLVideo.*;

/**
 * SDL3 窗口封装（结构对齐官方 {@code Lwjgl3Window}，Apache 2.0, See AUTHORS）：
 * 每窗口独立的 GL 上下文、{@link SDL3Graphics}、{@link SDL3Input}、runnables 队列；
 * 事件经 {@link SDL3Application} 主循环按 windowID 路由，再 postRunnable 到本窗口队列。
 */
public class SDL3Window implements Disposable {


    private long windowHandle;
    private long glContext;
    private int windowID;
    final ApplicationListener listener;
    private final Array<LifecycleListener> lifecycleListeners;
    final SDL3Application application;
    private boolean listenerInitialized = false;
    SDL3WindowListener windowListener;
    private SDL3Graphics graphics;
    private SDL3Input input;
    final SDL3ApplicationConfiguration config;
    private final Array<Runnable> runnables = new Array<>();
    private final Array<Runnable> executedRunnables = new Array<>();
    boolean iconified = false;
    boolean focused = false;
    boolean closeRequestedFlag = false;
    private boolean requestRendering = false;
    /** 一次拖放里收到的文件，等到 DROP_COMPLETE 一起交给 windowListener */
    private final java.util.ArrayList<String> pendingDropFiles = new java.util.ArrayList<>();

    SDL3Window(ApplicationListener listener, Array<LifecycleListener> lifecycleListeners,
               SDL3ApplicationConfiguration config, SDL3Application application) {
        this.listener = listener;
        this.lifecycleListeners = lifecycleListeners;
        this.windowListener = config.windowListener;
        this.config = config;
        this.application = application;
    }

    /** SDL 窗口与 GL 上下文创建（SDL3Application.createWindow 调用）。 */
    void create(long windowHandle, long glContext) {
        this.windowHandle = windowHandle;
        this.glContext = glContext;
        this.windowID = SDL_GetWindowID(windowHandle);
        this.input = new SDL3Input(this);
        this.graphics = new SDL3Graphics(this);
        // 注：拖动 resize 默认采用与官方 GLFW 后端一致的语义：拖动中画面冻结（模态循环阻塞主循环），
        // 松手后由 RESIZED 同步处理（renderOnResize）立即正确刷新。开着 liveResizeRendering 时拖动中
        // 由 resize watch 出帧，见 renderFromResizeWatch。
        if (windowListener != null) {
            windowListener.created(this);
        }
    }

    public long getWindowHandle() {
        return windowHandle;
    }

    public int getWindowID() {
        return windowID;
    }

    public long getGLContext() {
        return glContext;
    }

    // ------------------------------------------------------------------
    // 窗口事件（SDL3Application 按 windowID 路由后调用；语义对齐官方 GLFW 回调）
    // ------------------------------------------------------------------

    void handleWindowEvent(SDL_Event event) {
        int type = event.type();
        switch (type) {
            case SDL_EVENT_WINDOW_FOCUS_GAINED:
                postRunnable(() -> {
                    // 仅 pauseWhenLostFocus 场景配对 resume（最小化的恢复在 RESTORED 分支）
                    if (config.pauseWhenLostFocus) {
                        synchronized (lifecycleListeners) {
                            for (LifecycleListener l : lifecycleListeners) l.resume();
                        }
                        listener.resume();
                        if (graphics != null) graphics.resetDeltaTime();
                    }
                    if (windowListener != null) windowListener.focusGained();
                    focused = true;
                });
                break;
            case SDL_EVENT_WINDOW_FOCUS_LOST:
                postRunnable(() -> {
                    if (windowListener != null) windowListener.focusLost();
                    // 模拟 GLFW_AUTO_ICONIFY：全屏窗口失焦时自动最小化让出屏幕
                    if (config.autoIconify && graphics != null && graphics.isFullscreen()) {
                        iconifyWindow();
                    }
                    if (config.pauseWhenLostFocus) {
                        synchronized (lifecycleListeners) {
                            for (LifecycleListener l : lifecycleListeners) l.pause();
                        }
                        listener.pause();
                    }
                    focused = false;
                });
                break;
            case SDL_EVENT_WINDOW_MINIMIZED:
                postRunnable(() -> {
                    if (windowListener != null) windowListener.iconified(true);
                    iconified = true;
                    if (config.pauseWhenMinimized) {
                        synchronized (lifecycleListeners) {
                            for (LifecycleListener l : lifecycleListeners) l.pause();
                        }
                        listener.pause();
                    }
                });
                break;
            case SDL_EVENT_WINDOW_RESTORED:
                postRunnable(() -> {
                    if (windowListener != null) {
                        windowListener.iconified(false);
                        windowListener.maximized(false);
                    }
                    iconified = false;
                    if (config.pauseWhenMinimized) {
                        synchronized (lifecycleListeners) {
                            for (LifecycleListener l : lifecycleListeners) l.resume();
                        }
                        listener.resume();
                        if (graphics != null) graphics.resetDeltaTime();
                    }
                });
                break;
            case SDL_EVENT_WINDOW_MAXIMIZED:
                postRunnable(() -> {
                    if (windowListener != null) windowListener.maximized(true);
                });
                break;
            case SDL_EVENT_WINDOW_RESIZED: {
                // 同步渲染一帧（正常路径：poll 后主循环阶段）
                renderOnResize();
                break;
            }
            case SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED:
                // HiDPI 比例变化（RESIZED 通常伴随触发，只刷新帧缓冲信息不重复回调）
                postRunnable(() -> {
                    if (graphics != null) graphics.updateFramebufferInfo();
                });
                break;
            case SDL_EVENT_WINDOW_EXPOSED:
                postRunnable(() -> {
                    if (windowListener != null) windowListener.refreshRequested();
                    requestRendering();
                });
                break;
            case SDL_EVENT_WINDOW_CLOSE_REQUESTED:
                postRunnable(() -> {
                    if (windowListener == null || windowListener.closeRequested()) {
                        closeRequestedFlag = true;
                    }
                });
                break;
            case SDL_EVENT_WINDOW_SHOWN:
            case SDL_EVENT_WINDOW_HIDDEN:
            case SDL_EVENT_WINDOW_MOVED:
            case SDL_EVENT_WINDOW_DISPLAY_CHANGED:
            default:
                break;
        }
    }

    void handleDropEvent(SDL_Event event, boolean complete) {
        var drop = event.drop();
        int type = typeOf(event);
        String data = (type == SDL_EVENT_DROP_FILE || type == SDL_EVENT_DROP_TEXT) ? drop.dataString() : null;
        if (type == SDL_EVENT_DROP_BEGIN) {
            // 新的一次拖放开始了，上一次没走到 COMPLETE 的残余不要带进来
            pendingDropFiles.clear();
        } else if (type == SDL_EVENT_DROP_FILE && data != null) {
            // 一次拖放可以带好几个文件，每个一条 DROP_FILE；收齐了再一起交上去
            pendingDropFiles.add(data);
        } else if (type == SDL_EVENT_DROP_TEXT) {
            // SDL 3.4 在 Windows 上收拖放时先取"文本"后取"文件"：拖放源两种格式都给的时候（IDEA 的项目树这类），
            // 发来的是 DROP_TEXT 而不是 DROP_FILE，内容是那个文件的路径。指向一个存在的本地文件就当文件收下。
            String file = localFileOf(data);
            if (file != null) {
                pendingDropFiles.add(file);
            }
        }
        if (complete) {
            final String[] files = pendingDropFiles.toArray(new String[0]);
            pendingDropFiles.clear();
            if (files.length > 0) {
                postRunnable(() -> {
                    if (windowListener != null) windowListener.filesDropped(files);
                });
            }
        }
    }

    /**
     * 一段拖进来的文本要是指的是一个存在的本地文件，返回它的路径；否则 null。
     * 只认绝对路径（或者 {@code file:///} 开头的地址）：不带目录的文件名是碰巧和工作目录里的某个文件同名还是怎么回事，说不清。
     */
    private static String localFileOf(String text) {
        if (text == null) {
            return null;
        }
        String path = text.trim();
        if (path.isEmpty()) {
            return null;
        }
        if (path.regionMatches(true, 0, "file:", 0, 5)) {
            try {
                path = new java.io.File(new java.net.URI(path)).getAbsolutePath();   // 地址里的 %20 之类顺带解掉
            } catch (java.net.URISyntaxException | IllegalArgumentException e) {
                return null;
            }
        }
        java.io.File file = new java.io.File(path);
        return file.isAbsolute() && file.isFile() ? path : null;
    }

    private int typeOf(SDL_Event event) {
        return event.type();
    }

    // ------------------------------------------------------------------
    // 帧驱动（对齐官方 update()：渲染决策 + input drain + listener 生命周期）
    // ------------------------------------------------------------------

    boolean update() {
        if (!listenerInitialized) {
            initializeListener();
        }
        synchronized (runnables) {
            executedRunnables.addAll(runnables);
            runnables.clear();
        }
        for (Runnable runnable : executedRunnables) {
            runnable.run();
        }
        boolean shouldRender = executedRunnables.size > 0 || graphics.isContinuousRendering();
        executedRunnables.clear();

        if (!iconified) input.update();

        synchronized (this) {
            shouldRender |= requestRendering && !iconified;
            requestRendering = false;
        }

        if (shouldRender) {
            graphics.update();
            listener.render();
            SDL_GL_SwapWindow(getWindowHandle());
        }

        if (!iconified) input.prepareNext();

        return shouldRender;
    }

    /** 两帧同步出帧之间的最小间隔：拖动时缩放消息来得多密，出帧也不必超过这个频率。 */
    private static final long RESIZE_RENDER_MIN_INTERVAL_NANOS = 8_000_000L;
    /** 缩放停下来之后，心跳还继续补这么久的帧。 */
    private static final long HEARTBEAT_GRACE_NANOS = 300_000_000L;

    private long lastResizeRenderNanos;
    private long lastWatchResizeNanos;
    /** 上一次回调 listener.resize 时的尺寸；同一个尺寸不重复回调。 */
    private boolean listenerResized;
    private int listenerResizeWidth;
    private int listenerResizeHeight;

    /**
     * 同步出一帧：更新帧缓冲信息、把新尺寸告诉 listener、渲染并交换。主循环在 RESIZED 上调它
     * （松手之后、程序性缩放之后），开着实时出帧时 resize watch 在拖动过程中也调它
     * （{@link #renderFromResizeWatch}）。
     *
     * @return 这一帧是否真的画了。离上一帧太近的那一帧不画，但新尺寸照样会告诉 listener。
     */
    boolean renderOnResize() {
        if (graphics == null || !isListenerInitialized()) return false;
        SDL3Window previous = application.getCurrentWindow();
        if (previous != this) makeCurrent();
        try {
            graphics.updateFramebufferInfo();
            com.badlogic.gdx.graphics.glutils.HdpiUtils.glViewport(0, 0,
                    graphics.getWidth(), graphics.getHeight());
            boolean sizeChanged = resizeListener(graphics.getWidth(), graphics.getHeight());
            long now = System.nanoTime();
            if (now - lastResizeRenderNanos < RESIZE_RENDER_MIN_INTERVAL_NANOS) {
                // 这一帧不画。尺寸要是变了，非连续渲染模式下得有人来画下一帧。
                if (sizeChanged) requestRendering();
                return false;
            }
            lastResizeRenderNanos = now;
            graphics.update();
            listener.render();
            SDL_GL_SwapWindow(getWindowHandle());
            return true;
        } finally {
            if (previous != null && previous != this) previous.makeCurrent();
        }
    }

    /** 尺寸没变就不重复回调 listener.resize。@return 这次有没有回调 */
    private boolean resizeListener(int width, int height) {
        if (listenerResized && width == listenerResizeWidth && height == listenerResizeHeight) return false;
        listener.resize(width, height);
        // 回调要是抛了异常就不记：下一次还会用这个尺寸再通知一遍
        listenerResized = true;
        listenerResizeWidth = width;
        listenerResizeHeight = height;
        return true;
    }

    /**
     * resize watch 路径：主循环卡在 SDL 事件泵里的时候（Windows 上拖边框、拖标题栏的模态循环就发生在
     * 那里，主循环自己出不来帧），由 {@link SDL3Application} 的事件监视器直接调进来，同步出一帧。
     * 只在主线程上调。
     *
     * @param type  SDL_EVENT_WINDOW_RESIZED / SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED / SDL_EVENT_WINDOW_EXPOSED
     * @param data1 EXPOSED 时为 1 表示 SDL 的拖动心跳：进了模态循环 SDL 就挂一个约 10ms 的定时器，
     *               每次发一个这样的 EXPOSED，专门让应用重画
     * @return 是否真的画了一帧
     */
    boolean renderFromResizeWatch(int type, int data1, int data2) {
        if (watchSuppressed || graphics == null || !listenerInitialized || iconified) return false;
        // 全屏窗口不是拖出来的，它的尺寸变化都发生在 SDL 自己切全屏的调用栈里，那时不能渲染
        if (graphics.isFullscreen()) return false;
        long now = System.nanoTime();
        if (type == SDL_EVENT_WINDOW_EXPOSED) {
            // 心跳只在刚缩放过的一小段时间里出帧：拖住不动、或者显卡驱动晚一拍才认到新尺寸的那一帧，靠它补上。
            // 纯移动窗口（尺寸没变）不出帧，和不开实时出帧时一样。
            if (data1 != 1 || now - lastWatchResizeNanos > HEARTBEAT_GRACE_NANOS) return false;
        } else {
            lastWatchResizeNanos = now;
        }
        return renderOnResize();
    }

    /**
     * 程序性窗口操作（全屏切换 / SetWindowSize 等）期间置位：这些 SDL 调用会在自己的调用栈里同步触发
     * 尺寸消息，那时窗口改到一半，不能在上面渲染。SDL3Graphics 在这类调用前后 set true / false。
     */
    private volatile boolean watchSuppressed;

    void setWatchSuppressed(boolean suppressed) {
        this.watchSuppressed = suppressed;
    }

    boolean shouldClose() {
        return closeRequestedFlag;
    }

    void requestRendering() {
        synchronized (this) {
            this.requestRendering = true;
        }
    }

    void initializeListener() {
        if (!listenerInitialized) {
            listener.create();
            resizeListener(graphics.getWidth(), graphics.getHeight());
            listenerInitialized = true;
        }
    }

    /** 切换 GL 上下文与 Gdx 静态（多窗口关键，对齐官方 makeCurrent）。 */
    void makeCurrent() {
        Gdx.graphics = graphics;
        Gdx.gl32 = graphics.getGL32();
        Gdx.gl31 = Gdx.gl32 != null ? Gdx.gl32 : graphics.getGL31();
        Gdx.gl30 = Gdx.gl31 != null ? Gdx.gl31 : graphics.getGL30();
        Gdx.gl20 = Gdx.gl30 != null ? Gdx.gl30 : graphics.getGL20();
        Gdx.gl = Gdx.gl20;
        Gdx.input = input;

        SDL_GL_MakeCurrent(getWindowHandle(), getGLContext());
    }

    boolean isListenerInitialized() {
        return listenerInitialized;
    }

    // ------------------------------------------------------------------
    // 公共窗口 API（对齐官方）
    // ------------------------------------------------------------------

    public ApplicationListener getListener() {
        return listener;
    }

    public SDL3WindowListener getWindowListener() {
        return windowListener;
    }

    public void setWindowListener(SDL3WindowListener listener) {
        this.windowListener = listener;
    }

    /** 投递 Runnable 到本窗口事件队列（runnable 中访问 Gdx 静态时用它而非 Application#postRunnable）。 */
    public void postRunnable(Runnable runnable) {
        synchronized (runnables) {
            runnables.add(runnable);
        }
    }

    /** 设置窗口位置（逻辑坐标，跨显示器虚拟桌面）。 */
    public void setPosition(int x, int y) {
        SDL_SetWindowPosition(getWindowHandle(), x, y);
    }

    public int getPositionX() {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var x = stack.mallocInt(1);
            var y = stack.mallocInt(1);
            SDL_GetWindowPosition(getWindowHandle(), x, y);
            return x.get(0);
        }
    }

    public int getPositionY() {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var x = stack.mallocInt(1);
            var y = stack.mallocInt(1);
            SDL_GetWindowPosition(getWindowHandle(), x, y);
            return y.get(0);
        }
    }

    /** 设置窗口可见性（不可见窗口仍调用其 {@link ApplicationListener}）。 */
    public void setVisible(boolean visible) {
        if (visible) {
            SDL_ShowWindow(getWindowHandle());
        } else {
            SDL_HideWindow(getWindowHandle());
        }
    }

    /** 关闭本窗口（pause 并 dispose 关联 {@link ApplicationListener}）。 */
    public void closeWindow() {
        closeRequestedFlag = true;
    }

    /** 最小化（iconified 窗口在恢复前不调用其 {@link ApplicationListener}）。 */
    public void iconifyWindow() {
        SDL_MinimizeWindow(getWindowHandle());
    }

    public boolean isIconified() {
        return iconified;
    }

    /** 还原（取消最小化/最大化）。 */
    public void restoreWindow() {
        SDL_RestoreWindow(getWindowHandle());
    }

    /** 最大化。 */
    public void maximizeWindow() {
        SDL_MaximizeWindow(getWindowHandle());
    }

    /** 置前并获取输入焦点（窗口需可见且未最小化）。 */
    public void focusWindow() {
        SDL_RaiseWindow(getWindowHandle());
    }

    public boolean isFocused() {
        return focused;
    }

    /** 请求用户注意（任务栏闪烁）。 */
    public void flash() {
        try {
            org.lwjgl.sdl.SDLVideo.class.getMethod("SDL_FlashWindow", long.class, int.class)
                    .invoke(null, getWindowHandle(), 3 /* SDL_FLASH_BOUNCING_UNTIL_FOCUSED */);
        } catch (ReflectiveOperationException ignored) {
            // 绑定无该函数时忽略
        }
    }

    /** 设置窗口标题栏/任务栏图标（macOS 无效）。多尺寸时自动挑最接近 32-48px 的
     * （Windows 任务栏按 SM_CXICON 请求，过大尺寸的 HICON 兼容性差）。
     *
     * @return SDL_SetWindowIcon 是否成功 */
    public boolean setIcon(Pixmap... images) {
        if (com.badlogic.gdx.utils.SharedLibraryLoader.os == com.badlogic.gdx.utils.Os.MacOsX) return false;
        if (images == null || images.length == 0) return false;
        Pixmap best = images[0];
        for (Pixmap image : images) {
            int a = Math.abs(best.getWidth() - 40);
            int b = Math.abs(image.getWidth() - 40);
            if (b < a) best = image;
        }
        Pixmap copy = best;
        if (best.getFormat() != Pixmap.Format.RGBA8888) {
            copy = new Pixmap(best.getWidth(), best.getHeight(), Pixmap.Format.RGBA8888);
            copy.setBlending(Pixmap.Blending.None);
            copy.drawPixmap(best, 0, 0);
        }
        try {
            // 注：RGBA32 直传实测颜色正确（SDL 内部会做格式转换），勿手动转 BGRA——
            // 曾按 SDL main 分支源码断言（ARGB8888）改过一版 BGRA，实测通道错乱，已回滚
            SDL_Surface surface = SDLSurface.SDL_CreateSurfaceFrom(copy.getWidth(), copy.getHeight(),
                    SDLPixels.SDL_PIXELFORMAT_RGBA32, copy.getPixels(), copy.getWidth() * 4);
            if (surface == null) {
                throw new com.badlogic.gdx.utils.GdxRuntimeException(
                        "SDL_CreateSurfaceFrom failed: " + SDL3Util.getLastError());
            }
            boolean ok = SDL_SetWindowIcon(getWindowHandle(), surface);
            SDLSurface.SDL_DestroySurface(surface);
            return ok;
        } finally {
            if (copy != best) copy.dispose();
        }
    }

    public void setTitle(CharSequence title) {
        SDL_SetWindowTitle(getWindowHandle(), title);
    }

    /** 置顶 / 取消置顶：压在别的窗口上面（{@code SDL_SetWindowAlwaysOnTop}）。 */
    public void setAlwaysOnTop(boolean onTop) {
        SDL_SetWindowAlwaysOnTop(getWindowHandle(), onTop);
    }

    /** 现在是不是置顶（窗口标志 {@code SDL_WINDOW_ALWAYS_ON_TOP}）。 */
    public boolean isAlwaysOnTop() {
        return (SDL_GetWindowFlags(getWindowHandle()) & SDL_WINDOW_ALWAYS_ON_TOP) != 0;
    }

    /** 设置窗口最小/最大尺寸限制（-1 不限制；全屏或不可调整大小时无效）。 */
    public void setSizeLimits(int minWidth, int minHeight, int maxWidth, int maxHeight) {
        if (minWidth > -1) SDL_SetWindowMinimumSize(getWindowHandle(), minWidth, minHeight > -1 ? minHeight : minWidth);
        if (minHeight > -1 && minWidth <= -1) SDL_SetWindowMinimumSize(getWindowHandle(), 0, minHeight);
        if (maxWidth > -1) SDL_SetWindowMaximumSize(getWindowHandle(), maxWidth, maxHeight > -1 ? maxHeight : maxWidth);
        if (maxHeight > -1 && maxWidth <= -1) SDL_SetWindowMaximumSize(getWindowHandle(), 0, maxHeight);
    }

    SDL3Graphics getGraphics() {
        return graphics;
    }

    SDL3Input getInput() {
        return input;
    }

    SDL3ApplicationConfiguration getConfig() {
        return config;
    }

    @Override
    public void dispose() {
        if (input != null) input.setTextInputEnabled(false);
        listener.pause();
        listener.dispose();
        if (graphics != null) graphics.dispose();
        if (input != null) input.dispose();
        if (getGLContext() != 0) SDL_GL_DestroyContext(getGLContext());
        if (getWindowHandle() != 0) SDL_DestroyWindow(getWindowHandle());
    }

    @Override
    public int hashCode() {
        final int prime = 31;
        return prime * 1 + (int) (getWindowHandle() ^ (getWindowHandle() >>> 32));
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (obj == null || getClass() != obj.getClass()) return false;
        return getWindowHandle() == ((SDL3Window) obj).getWindowHandle();
    }
}
