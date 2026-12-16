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
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input.OnscreenKeyboardType;
import com.badlogic.gdx.Input.TextInputListener;
import com.badlogic.gdx.graphics.GL20;

/**
 * "后端里不许有 AWT / Swing"落到行为上的无头自检（窗口隐藏）。类文件里没有 AWT 是 {@code :sdl3:noDesktopCheck} 查的；
 * 这儿核的是去掉之后两个接口的实际表现：
 * <ul>
 *   <li>{@code Gdx.net.openURI}：交给了 SDL。写坏的地址（空的、带空格的）当场挡掉、返回 false、不抛异常——
 *       和以前 {@code java.awt.Desktop} 那条路一样（Windows 拿着坏地址去开，会弹"你要如何打开这个东西"，所以不能放过去）；</li>
 *   <li>{@code Gdx.input.getTextInput}：没有 Swing 的输入框了，按 libGDX 的约定在<b>渲染线程</b>上回调"取消了"，
 *       而且不当场调（"对话框关掉以后才调"）。</li>
 * </ul>
 *
 * <p><b>真打开一个地址默认不跑</b>（会开浏览器 / 邮件客户端，无头自检不该动这些）：设环境变量
 * {@code SDL3_PROBE_OPEN_URL=地址} 才跑，并把 {@code openURI} 的返回值当成一项核对（SDL 说交出去了就算对；
 * 系统那边是不是真弹出了浏览器，只有人看得见）。</p>
 *
 * <p>用法：{@code ./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.DesktopFreeSelfCheck}。
 * 每项打一行"{@code ：对，}"或"{@code ：不对，}"，末尾有不对的再打一行"{@code 步骤失败}"。</p>
 */
public final class DesktopFreeSelfCheck {

    private static final String TAG = "[DesktopFree] ";
    /** 设了它就真打开这个地址（见类注释）。 */
    static final String PROBE_URL = "SDL3_PROBE_OPEN_URL";
    private static int pass;
    private static int fail;

    private DesktopFreeSelfCheck() {
    }

    public static void main(String[] args) {
        SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
        config.setTitle("gdx-backend desktop-free self check");
        config.setWindowedMode(320, 240);
        config.setInitialVisible(false);   // 窗口不出现在屏幕上
        config.setVSyncEnabled(false);
        config.setForegroundFPS(60);
        config.disableAudio(true);
        new SDL3Application(new Probe(), config);   // 主循环，Probe 自己会退

        System.out.println(TAG + "共 " + (pass + fail) + " 项：对 " + pass + "，不对 " + fail);
        if (fail > 0) {
            System.out.println("步骤失败");
        }
        System.exit(fail == 0 ? 0 : 1);
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
        } else {
            fail++;
        }
        System.out.println(TAG + name + "：" + (ok ? "对" : "不对") + "，" + detail);
    }

    private static final class Probe extends ApplicationAdapter {
        private Thread renderThread;
        private Recorder fourArgs, fiveArgs;
        private int frame;

        @Override
        public void create() {
            renderThread = Thread.currentThread();
            badUris();
        }

        @Override
        public void render() {
            Gdx.gl20.glClearColor(0.2f, 0.2f, 0.2f, 1f);
            Gdx.gl20.glClear(GL20.GL_COLOR_BUFFER_BIT);
            switch (frame++) {
                case 5 -> askForText();       // 等启动时的事都落定
                case 8 -> {                   // 中间这几帧，排到下一帧的回调已经跑过了
                    evaluateText();
                    Gdx.app.exit();
                }
                default -> {
                }
            }
        }

        /** 写坏的地址：返回 false、不抛异常。 */
        private void badUris() {
            String[] bad = {null, "", "   ", "not a url", "https://example.com/a b", "https://exa mple.com", "ht tp://x", "://no-scheme"};
            for (String uri : bad) {
                boolean got;
                try {
                    got = Gdx.net.openURI(uri);
                } catch (Throwable t) {
                    check("openURI(" + show(uri) + ")", false, "抛异常 " + t);
                    continue;
                }
                check("openURI(" + show(uri) + ") 写坏的地址：返回 false、不抛异常", !got, "返回 " + got);
            }
        }

        /** 真打开一个地址：只有设了环境变量才跑。 */
        private static void realOpen() {
            String url = System.getenv(PROBE_URL);
            if (url == null || url.isBlank()) {
                System.out.println(TAG + "真打开一个地址：没跑（无头自检不动浏览器 / 邮件客户端；要跑就设环境变量 " + PROBE_URL + "=地址）");
                return;
            }
            boolean got;
            try {
                got = Gdx.net.openURI(url);
            } catch (Throwable t) {
                check("真打开 " + url, false, "抛异常 " + t);
                return;
            }
            check("真打开 " + url + "：SDL 说交出去了（系统那边弹没弹，人看一眼）", got, "返回 " + got);
        }

        private void askForText() {
            fourArgs = new Recorder();
            Gdx.input.getTextInput(fourArgs, "标题", "原文字", "提示");
            fiveArgs = new Recorder();
            Gdx.input.getTextInput(fiveArgs, "标题", "原文字", "提示", OnscreenKeyboardType.NumberPad);
            // 没有输入框，所以调用返回的时候一次回调都不该发生
            check("getTextInput（四个参数的）：调用返回的时候还没回调（不当场调）", fourArgs.calls() == 0, fourArgs.toString());
            check("getTextInput（带键盘类型的）：调用返回的时候还没回调（不当场调）", fiveArgs.calls() == 0, fiveArgs.toString());
        }

        private void evaluateText() {
            textResult("getTextInput（四个参数的）", fourArgs);
            textResult("getTextInput（带键盘类型的）", fiveArgs);
            realOpen();
        }

        private void textResult(String what, Recorder recorder) {
            check(what + "：在渲染线程上回调了一次「取消」，没有回调「输入」",
                    recorder.canceled == 1 && recorder.input == 0 && renderThread.getName().equals(recorder.thread),
                    "取消 " + recorder.canceled + " 次、输入 " + recorder.input + " 次" + (recorder.thread == null ? "" : "，在「" + recorder.thread
                            + "」上调的（渲染线程是「" + renderThread.getName() + "」）"));
        }
    }

    /** 记 getTextInput 的回调：调了几次、在哪个线程上。 */
    private static final class Recorder implements TextInputListener {
        int canceled, input;
        String thread;

        int calls() {
            return canceled + input;
        }

        @Override
        public void input(String text) {
            input++;
            thread = Thread.currentThread().getName();
        }

        @Override
        public void canceled() {
            canceled++;
            thread = Thread.currentThread().getName();
        }

        @Override
        public String toString() {
            return "取消 " + canceled + " 次、输入 " + input + " 次";
        }
    }

    private static String show(String uri) {
        return uri == null ? "null" : "「" + uri + "」";
    }
}
