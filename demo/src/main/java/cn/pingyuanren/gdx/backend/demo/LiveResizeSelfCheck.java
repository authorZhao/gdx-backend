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
import cn.pingyuanren.gdx.backends.sdl3.SDL3Window;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.MemoryStack;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * resize watch（拖边框时实时出帧）的无头自检：窗口隐藏，全程不出现在屏幕上。
 *
 * <p>拖边框时发生的事是"主循环卡在 SDL 事件泵里的时候，缩放消息到了"。这里用两条 Win32 调用把它原样造出来：</p>
 * <ul>
 *   <li>另起一条线程调 {@code SetWindowPos} 改窗口大小。消息由主线程在 SDL 的事件泵里处理，和用户拖边框走的是同一条路
 *       （都是 Windows 发给主线程的缩放消息，在 {@code SDL_PollEvent} 里派发）。</li>
 *   <li>{@code SendMessage} 发 {@code WM_ENTERSIZEMOVE} / {@code WM_EXITSIZEMOVE}，让 SDL 以为进了拖动的模态循环——
 *       它只在那时候挂 10ms 的心跳定时器。</li>
 * </ul>
 *
 * <p>造不出来、只能靠人拖一下才知道的：真拖起来黑不黑、跟手不跟手。</p>
 *
 * <p>用法：{@code ./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.LiveResizeSelfCheck}。
 * 每项打一行"{@code ：对，}"或"{@code ：不对，}"，末尾有不对的再打一行"{@code 步骤失败}"。</p>
 */
public final class LiveResizeSelfCheck {

    private static final String TAG = "[ResizeWatch] ";

    /** A 轮：完整流程。其余各轮只验"开 / 关"这两种状态下缩放是怎么被处理的。E 轮：主循环里抛异常时的收尾。 */
    private enum Mode {FULL, ON, OFF, DIE}

    private static int pass;
    private static int fail;

    // ---- Win32 ----
    private static final int SWP_NOMOVE = 0x0002;
    private static final int SWP_NOZORDER = 0x0004;
    private static final int SWP_NOACTIVATE = 0x0010;
    private static final int WM_ENTERSIZEMOVE = 0x0231;
    private static final int WM_EXITSIZEMOVE = 0x0232;
    private static MethodHandle setWindowPos;
    private static MethodHandle sendMessage;
    private static MethodHandle getClientRect;
    private static MethodHandle getWindowRect;

    private LiveResizeSelfCheck() {
    }

    public static void main(String[] args) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            System.out.println(TAG + "这项自检靠 Win32 的 SetWindowPos / SendMessage 造缩放消息，只在 Windows 上跑：跳过");
            System.exit(0);
        }
        if (!initWin32()) {
            System.out.println("步骤失败");
            System.exit(1);
        }

        runPhase("A 配置打开、走完整流程", true, null, Mode.FULL);
        runPhase("B 配置关闭（默认）", false, null, Mode.OFF);
        runPhase("C 配置关、-Dsdl3.liveResize=true 盖过它", false, "true", Mode.ON);
        runPhase("D 配置开、-Dsdl3.liveResize=false 盖过它", true, "false", Mode.OFF);
        runPhase("E render 里抛出没接住的异常", true, null, Mode.DIE);

        System.out.println(TAG + "共 " + (pass + fail) + " 项：对 " + pass + "，不对 " + fail);
        if (fail > 0) {
            System.out.println("步骤失败");
        }
        System.exit(fail == 0 ? 0 : 1);
    }

    private static boolean initWin32() {
        try {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", Arena.ofShared());
            setWindowPos = linker.downcallHandle(user32.find("SetWindowPos").orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT));
            sendMessage = linker.downcallHandle(user32.find("SendMessageW").orElseThrow(),
                    FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG));
            getClientRect = linker.downcallHandle(user32.find("GetClientRect").orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
            getWindowRect = linker.downcallHandle(user32.find("GetWindowRect").orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
            return true;
        } catch (Throwable t) {
            System.out.println(TAG + "绑 user32 的 SetWindowPos / SendMessageW：不对，" + t);
            return false;
        }
    }

    private static void runPhase(String phase, boolean configFlag, String propertyOverride, Mode mode) {
        if (propertyOverride == null) {
            System.clearProperty("sdl3.liveResize");
        } else {
            System.setProperty("sdl3.liveResize", propertyOverride);
        }
        SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
        config.setTitle("gdx-backend live resize self check");
        config.setWindowedMode(640, 480);
        config.setInitialVisible(false);   // 窗口不出现在屏幕上
        config.setVSyncEnabled(false);
        config.setForegroundFPS(60);
        config.setLiveResizeRendering(configFlag);
        config.disableAudio(true);

        System.out.println(TAG + "== " + phase + " ==");
        Probe probe = new Probe(phase, mode);
        Throwable escaped = null;
        try {
            new SDL3Application(probe, config);   // 主循环，Probe 自己会退
        } catch (Throwable t) {
            escaped = t;
        }
        if (mode == Mode.DIE) {
            // 收尾要是做了两遍（SDL_Quit、释放同一块 native 内存），进程会在异常栈打出来之前就被系统杀掉
            check(phase + "：异常原样抛回给调用方，进程没有无声地死掉", escaped == probe.thrown,
                    escaped == null ? "什么都没抛出来" : String.valueOf(escaped));
        } else {
            check(phase + "：主循环正常退出", probe.exitSeen && escaped == null,
                    !probe.exitSeen ? "没走到退出那一步 " + escaped
                            : escaped == null ? "Probe 自己调的退出" : "退出时抛了 " + escaped);
        }
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
        } else {
            fail++;
        }
        System.out.println(TAG + name + "：" + (ok ? "对" : "不对") + "，" + detail);
    }

    /** 一次 resize 回调当时的现场。 */
    private record ResizeRecord(int width, int height, boolean insidePump, String thread,
                                int graphicsWidth, int graphicsHeight, int viewportWidth, int viewportHeight,
                                long frameId) {
    }

    private static final class Probe extends ApplicationAdapter {
        private final String phase;
        private final Mode mode;
        private final List<ResizeRecord> resizes = new ArrayList<>();
        /** 在 SDL 事件泵里出的帧——只可能是 resize watch 出的 */
        private int pumpRenders;
        private int normalRenders;
        private int step;
        private long stepStartedNs;
        private long landedAtNs;
        private int gcRounds;
        private boolean throwInResize;
        /** E 轮里 render 故意抛的那个异常 */
        private RuntimeException thrown;
        private boolean exitSeen;
        private String mainThreadName;
        private long handle;
        private long hwnd;
        private SDL3Application app;

        // 各步用的读数（-1 = 还没记）
        private long liveBefore;
        private int pumpBefore;
        private int pumpAtLanding = -1;
        private int pumpAtIdle = -1;
        private volatile boolean setWindowPosOk;
        private volatile String setWindowPosError;

        Probe(String phase, Mode mode) {
            this.phase = phase;
            this.mode = mode;
        }

        @Override
        public void create() {
            mainThreadName = Thread.currentThread().getName();
            app = (SDL3Application) Gdx.app;
            SDL3Window window = app.getWindows().first();
            handle = window.getWindowHandle();
            hwnd = SDLProperties.SDL_GetPointerProperty(SDLVideo.SDL_GetWindowProperties(handle),
                    SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
            check(phase + "：拿得到原生窗口句柄", hwnd != 0, "hwnd=0x" + Long.toHexString(hwnd));
            stepStartedNs = System.nanoTime();
        }

        @Override
        public void resize(int width, int height) {
            int viewportWidth;
            int viewportHeight;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer viewport = stack.mallocInt(4);
                Gdx.gl20.glGetIntegerv(GL20.GL_VIEWPORT, viewport);
                viewportWidth = viewport.get(2);
                viewportHeight = viewport.get(3);
            }
            boolean insidePump = app != null && app.isInsideEventPump();
            resizes.add(new ResizeRecord(width, height, insidePump, Thread.currentThread().getName(),
                    Gdx.graphics.getWidth(), Gdx.graphics.getHeight(), viewportWidth, viewportHeight,
                    Gdx.graphics.getFrameId()));
            if (throwInResize && insidePump) {
                // 只在 resize watch 的那一帧里抛：那才是要验的"回调里出了异常"
                throwInResize = false;
                throw new IllegalStateException("自检：resize 里故意抛的");
            }
        }

        @Override
        public void render() {
            boolean insidePump = app != null && app.isInsideEventPump();
            if (insidePump) {
                pumpRenders++;
            } else {
                normalRenders++;
            }
            Gdx.gl20.glClearColor(0.2f, 0.3f, 0.4f, 1f);
            Gdx.gl20.glClear(GL20.GL_COLOR_BUFFER_BIT);
            if (!insidePump) {
                tick();   // 步骤只按主循环的帧往前走；resize watch 出的帧只计数
            }
        }

        private void tick() {
            long now = System.nanoTime();
            if (mode == Mode.DIE) {
                if (normalRenders >= 30) {
                    thrown = new IllegalStateException("自检：render 里故意抛的");
                    throw thrown;
                }
                return;
            }
            switch (step) {
                case 0 -> {
                    // 等启动时的事都落定，记下基线，然后在另一条线程上把窗口改大
                    if (normalRenders >= 30) {
                        resizes.clear();
                        liveBefore = app.getLiveResizeFrames();
                        pumpBefore = pumpRenders;
                        check(phase + "：平时出帧不在 SDL 事件泵里", pumpBefore == 0 && liveBefore == 0,
                                "泵里出的帧=" + pumpBefore + "，live resize 帧=" + liveBefore
                                        + "；起始窗口 " + describeWindowSize());
                        askResize(700, 520);
                        stepStartedNs = now;
                        step = 1;
                    }
                }
                case 1 -> {
                    ResizeRecord r = lastResizeTo(700, 520);
                    if (r != null && Gdx.graphics.getFrameId() > r.frameId() + 5) {
                        evaluate(r);
                        if (mode != Mode.FULL) {
                            benchEvents();
                            exit();
                            return;
                        }
                        resizes.clear();
                        liveBefore = app.getLiveResizeFrames();
                        pumpBefore = pumpRenders;
                        // 应用自己在主线程上调 SDL 改窗口：事件是在这个调用的栈里推出来的，不该惊动 resize watch
                        SDLVideo.SDL_SetWindowSize(handle, 640, 480);
                        stepStartedNs = now;
                        step = 2;
                    } else {
                        timeout(now, "等 700x520 的缩放落地");
                    }
                }
                case 2 -> {
                    List<ResizeRecord> hits = resizesTo(640, 480);
                    if (!hits.isEmpty() && Gdx.graphics.getFrameId() > hits.get(hits.size() - 1).frameId() + 5) {
                        // 看第一个回调：它要是发生在 SDL_SetWindowSize 自己的调用栈里，就说明 watch 在不该出帧的地方出了帧
                        ResizeRecord first = hits.get(0);
                        check(phase + "：应用自己调 SDL_SetWindowSize，resize 回调走主循环的老路", !first.insidePump(),
                                "第一次回调 insideEventPump=" + first.insidePump() + "，共 " + hits.size() + " 次");
                        check(phase + "：应用自己调 SDL_SetWindowSize，不惊动 resize watch",
                                app.getLiveResizeFrames() == liveBefore && pumpRenders == pumpBefore,
                                "live resize 帧 " + liveBefore + "→" + app.getLiveResizeFrames()
                                        + "，泵里出的帧 " + pumpBefore + "→" + pumpRenders);
                        step = 3;
                    } else {
                        timeout(now, "等 SDL_SetWindowSize(640x480) 落地");
                    }
                }
                case 3 -> {
                    // 回调对象被回收过一轮之后，watch 还得在
                    System.gc();
                    if (++gcRounds >= 5) {
                        resizes.clear();
                        liveBefore = app.getLiveResizeFrames();
                        pumpBefore = pumpRenders;
                        askResize(660, 500);
                        stepStartedNs = now;
                        step = 4;
                    }
                }
                case 4 -> {
                    ResizeRecord r = lastResizeTo(660, 500);
                    if (r == null) {
                        timeout(now, "等 660x500 的缩放落地");
                    } else if (Gdx.graphics.getFrameId() > r.frameId() + 5 && landedAtNs == 0) {
                        landedAtNs = now;
                        evaluate(r);
                    } else if (landedAtNs != 0 && now - landedAtNs >= 350_000_000L) {
                        // 上一次缩放已经出了补帧的宽限，这会儿进"拖动的模态循环"：SDL 这时才挂心跳定时器
                        sendWindowMessage(WM_ENTERSIZEMOVE);
                        pumpBefore = pumpRenders;
                        stepStartedNs = now;
                        step = 5;
                    }
                }
                case 5 -> {
                    // 在模态循环里但尺寸没变（等于只是按住边框没动）：心跳不该白画
                    if (now - stepStartedNs >= 400_000_000L) {
                        check(phase + "：模态循环里尺寸没变，心跳不白画", pumpRenders == pumpBefore,
                                "这 400ms 里泵里出的帧 " + pumpBefore + "→" + pumpRenders);
                        pumpAtLanding = -1;
                        landedAtNs = 0;
                        askResize(680, 510);
                        step = 6;
                    }
                }
                case 6 -> {
                    ResizeRecord r = lastResizeTo(680, 510);
                    if (r == null) {
                        timeout(now, "等模态循环里的 680x510");
                    } else if (pumpAtLanding < 0) {
                        pumpAtLanding = pumpRenders;   // 缩放刚落地
                        landedAtNs = now;
                        stepStartedNs = now;
                    } else if (now - landedAtNs >= 200_000_000L) {
                        check(phase + "：模态循环里缩放之后，心跳接着补帧", pumpRenders > pumpAtLanding,
                                "落地时泵里出的帧=" + pumpAtLanding + "，200ms 后=" + pumpRenders);
                        stepStartedNs = now;
                        step = 7;
                    }
                }
                case 7 -> {
                    long elapsed = now - stepStartedNs;
                    if (elapsed >= 300_000_000L && pumpAtIdle < 0) {
                        pumpAtIdle = pumpRenders;      // 离最后一次缩放已 500ms，早过了补帧的宽限
                    } else if (elapsed >= 600_000_000L) {
                        check(phase + "：停住以后心跳不再出帧", pumpRenders == pumpAtIdle,
                                "停住 500ms 时=" + pumpAtIdle + "，800ms 时=" + pumpRenders);
                        sendWindowMessage(WM_EXITSIZEMOVE);
                        resizes.clear();
                        throwInResize = true;
                        askResize(640, 480);
                        stepStartedNs = now;
                        step = 8;
                    }
                }
                case 8 -> {
                    ResizeRecord r = lastResizeTo(640, 480);
                    if (r != null && Gdx.graphics.getFrameId() > r.frameId() + 5) {
                        List<ResizeRecord> hits = resizesTo(640, 480);
                        check(phase + "：resize 回调在 resize watch 里抛了异常，异常被接住、进程还在、后面照常出帧",
                                !hits.isEmpty() && hits.get(0).insidePump(),
                                "第一次是在事件泵里调的=" + (hits.isEmpty() ? null : hits.get(0).insidePump())
                                        + "，这个尺寸一共调了 " + hits.size() + " 次");
                        exit();
                    } else {
                        timeout(now, "等抛异常那次的 640x480");
                    }
                }
                default -> exit();
            }
        }

        /** 缩放落地之后各项通用的核对。 */
        private void evaluate(ResizeRecord r) {
            List<ResizeRecord> hits = resizesTo(r.width(), r.height());
            if (mode == Mode.OFF) {
                check(phase + "：resize 回调不在 SDL 事件泵里（主循环的老路）", !r.insidePump(),
                        "insideEventPump=" + r.insidePump() + "，" + r.width() + "x" + r.height());
                check(phase + "：没有 live resize 帧",
                        app.getLiveResizeFrames() == liveBefore && pumpRenders == pumpBefore,
                        "live resize 帧 " + liveBefore + "→" + app.getLiveResizeFrames()
                                + "，泵里出的帧 " + pumpBefore + "→" + pumpRenders);
            } else {
                check(phase + "：缩放落地时 resize 回调已经在 SDL 事件泵里调过了", r.insidePump(),
                        "insideEventPump=" + r.insidePump() + "，" + r.width() + "x" + r.height());
                check(phase + "：回调在主线程上", r.thread().equals(mainThreadName),
                        "线程=" + r.thread() + "，主线程=" + mainThreadName);
                check(phase + "：这一帧算在 live resize 上",
                        app.getLiveResizeFrames() > liveBefore && pumpRenders > pumpBefore,
                        "live resize 帧 " + liveBefore + "→" + app.getLiveResizeFrames()
                                + "，泵里出的帧 " + pumpBefore + "→" + pumpRenders);
            }
            check(phase + "：同一个尺寸只回调一次 listener.resize", hits.size() == 1, "共 " + hits.size() + " 次");
            check(phase + "：回调时 graphics 的尺寸已经是新尺寸",
                    r.graphicsWidth() == r.width() && r.graphicsHeight() == r.height(),
                    "graphics=" + r.graphicsWidth() + "x" + r.graphicsHeight());
            check(phase + "：回调时视口已经是新尺寸",
                    r.viewportWidth() == r.width() && r.viewportHeight() == r.height(),
                    "视口=" + r.viewportWidth() + "x" + r.viewportHeight());
            check(phase + "：SetWindowPos 成功", setWindowPosOk, String.valueOf(setWindowPosError));
        }

        /**
         * 粗量一下监视器给"每个事件"添的开销：推一个用户事件、再把它取出来，重复 20 万次，报平均耗时。
         * B / D 轮开关是关的，C 轮是开的，两者相减就是监视器那一次回调的代价。
         */
        private void benchEvents() {
            SDL_Event pushed = SDL_Event.calloc();
            SDL_Event drained = SDL_Event.calloc();
            try {
                pushed.type(SDLEvents.SDL_EVENT_USER);
                for (int i = 0; i < 50_000; i++) {   // 先热身
                    SDLEvents.SDL_PushEvent(pushed);
                    SDLEvents.SDL_PollEvent(drained);
                }
                final int rounds = 200_000;
                long started = System.nanoTime();
                for (int i = 0; i < rounds; i++) {
                    SDLEvents.SDL_PushEvent(pushed);
                    SDLEvents.SDL_PollEvent(drained);
                }
                long perEvent = (System.nanoTime() - started) / rounds;
                System.out.println(TAG + phase + "：推一个事件再取出来，平均每个 " + perEvent + " ns");
            } finally {
                pushed.close();
                drained.close();
            }
        }

        /** 超过 3 秒没等到就记一项不对并退出。@return 是否超时 */
        private boolean timeout(long now, String what) {
            if (now - stepStartedNs <= 3_000_000_000L) return false;
            check(phase + "：" + what, false, "3 秒没等到。SetWindowPos 成功=" + setWindowPosOk + " " + setWindowPosError
                    + "；窗口现在 " + describeWindowSize() + "；收到过的 resize 回调 " + describeResizes());
            exit();
            return true;
        }

        private String describeWindowSize() {
            StringBuilder sb = new StringBuilder();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer w = stack.mallocInt(1);
                IntBuffer h = stack.mallocInt(1);
                if (SDLVideo.SDL_GetWindowSize(handle, w, h)) {
                    sb.append("逻辑 ").append(w.get(0)).append('x').append(h.get(0));
                }
                w.rewind();
                h.rewind();
                if (SDLVideo.SDL_GetWindowSizeInPixels(handle, w, h)) {
                    sb.append("，像素 ").append(w.get(0)).append('x').append(h.get(0));
                }
            }
            sb.append("，graphics ").append(Gdx.graphics.getWidth()).append('x').append(Gdx.graphics.getHeight());
            return sb.toString();
        }

        private String describeResizes() {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < resizes.size(); i++) {
                ResizeRecord r = resizes.get(i);
                if (i > 0) sb.append(", ");
                sb.append(r.width()).append('x').append(r.height()).append(r.insidePump() ? "(泵里)" : "(主循环)");
            }
            return sb.append(']').toString();
        }

        private void exit() {
            exitSeen = true;
            Gdx.app.exit();
        }

        private List<ResizeRecord> resizesTo(int width, int height) {
            List<ResizeRecord> out = new ArrayList<>();
            for (ResizeRecord r : resizes) {
                if (r.width() == width && r.height() == height) out.add(r);
            }
            return out;
        }

        private ResizeRecord lastResizeTo(int width, int height) {
            List<ResizeRecord> hits = resizesTo(width, height);
            return hits.isEmpty() ? null : hits.get(hits.size() - 1);
        }

        /**
         * 在另一条线程上把窗口的客户区改成 width x height：消息由主线程在 SDL 的事件泵里处理。
         * SetWindowPos 定的是带边框和标题栏的外框大小，先量一下边框占多少，加上去。
         */
        private void askResize(int width, int height) {
            setWindowPosOk = false;
            setWindowPosError = null;
            long target = hwnd;
            Thread.ofVirtual().name("self-check-resize").start(() -> {
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment window = MemorySegment.ofAddress(target);
                    MemorySegment client = arena.allocate(16, 4);
                    MemorySegment outer = arena.allocate(16, 4);
                    if ((int) getClientRect.invoke(window, client) == 0 || (int) getWindowRect.invoke(window, outer) == 0) {
                        setWindowPosError = "GetClientRect / GetWindowRect 失败";
                        return;
                    }
                    int extraWidth = (outer.get(JAVA_INT, 8) - outer.get(JAVA_INT, 0))
                            - (client.get(JAVA_INT, 8) - client.get(JAVA_INT, 0));
                    int extraHeight = (outer.get(JAVA_INT, 12) - outer.get(JAVA_INT, 4))
                            - (client.get(JAVA_INT, 12) - client.get(JAVA_INT, 4));
                    int ok = (int) setWindowPos.invoke(window, MemorySegment.NULL, 0, 0,
                            width + extraWidth, height + extraHeight, SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE);
                    setWindowPosOk = ok != 0;
                    if (ok == 0) {
                        setWindowPosError = "SetWindowPos 返回 0";
                    }
                } catch (Throwable t) {
                    setWindowPosError = t.toString();
                }
            });
        }

        private void sendWindowMessage(int message) {
            try {
                sendMessage.invoke(MemorySegment.ofAddress(hwnd), message, 0L, 0L);
            } catch (Throwable t) {
                check(phase + "：发窗口消息 0x" + Integer.toHexString(message), false, String.valueOf(t));
                exit();
            }
        }
    }
}
