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
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.graphics.GL20;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDLEvents;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 鼠标键映射的无头自检：窗口隐藏，往 SDL 的队列里塞鼠标键事件（和真事件同一种结构、同一条路：主循环取、交给输入），
 * 看应用那头收到的 {@code touchDown / touchUp} 是 libGDX 的哪个键。
 *
 * <p>起因：gdx-md 里做右键菜单，真窗口里按右键没反应——后端把 SDL 的键号直接减了一当 libGDX 的键号用，
 * 可是两边的顺序不一样：SDL 是 左=1 中=2 右=3，libGDX {@code Input.Buttons} 是 LEFT=0 <b>RIGHT=1</b> MIDDLE=2。
 * 结果真右键到了应用那儿成了 MIDDLE。</p>
 *
 * <p>用法：{@code ./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.MouseButtonSelfCheck}。
 * 每项打一行"{@code ：对，}"或"{@code ：不对，}"，末尾有不对的再打一行"{@code 步骤失败}"。</p>
 */
public final class MouseButtonSelfCheck {

    private static final String TAG = "[MouseButton] ";
    private static int pass;
    private static int fail;

    private MouseButtonSelfCheck() {
    }

    public static void main(String[] args) {
        SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
        config.setTitle("gdx-backend mouse button self check");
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

    /** 反射调 {@code SDL3Input} 里的两个纯函数（private / 包级的，自检在别的包里）。 */
    private static Object call(String method, int argument) throws Exception {
        Class<?> input = Class.forName("cn.pingyuanren.gdx.backends.sdl3.SDL3Input");
        Method m = input.getDeclaredMethod(method, int.class);
        m.setAccessible(true);
        return m.invoke(null, argument);
    }

    private static final class Probe extends ApplicationAdapter implements InputProcessor {
        /** 收到的键，按先后：{@code "down 1"} 这种（数字是 libGDX 的键号）。 */
        private final List<String> seen = new ArrayList<>();
        private int frame;
        private int windowId;

        @Override
        public void create() {
            Gdx.input.setInputProcessor(this);
            windowId = ((SDL3Application) Gdx.app).getWindows().first().getWindowID();
        }

        @Override
        public void render() {
            Gdx.gl20.glClearColor(0.2f, 0.2f, 0.2f, 1f);
            Gdx.gl20.glClear(GL20.GL_COLOR_BUFFER_BIT);
            switch (frame++) {
                case 5 -> pushButtons();          // 等启动时的事都落定
                case 8 -> {                       // 队列里的这一帧已经派发给应用了
                    evaluate();
                    Gdx.app.exit();
                }
                default -> {
                }
            }
        }

        /** SDL 的五个键各按一下、松一下：左(1) 中(2) 右(3) 侧键 X1(4) X2(5)。 */
        private void pushButtons() {
            for (int sdl = 1; sdl <= 5; sdl++) {
                push(sdl, true);
                push(sdl, false);
            }
        }

        private void push(int sdlButton, boolean down) {
            SDL_Event ev = SDL_Event.calloc();
            try {
                ev.type(down ? SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN : SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP);
                ev.button().windowID(windowId).button((byte) sdlButton).down(down).x(10).y(10).clicks((byte) 1);
                SDLEvents.SDL_PushEvent(ev);
            } finally {
                ev.free();
            }
        }

        private void evaluate() {
            String[] names = {"左键", "中键", "右键", "侧键 X1（后退）", "侧键 X2（前进）"};
            int[] want = {com.badlogic.gdx.Input.Buttons.LEFT, com.badlogic.gdx.Input.Buttons.MIDDLE,
                    com.badlogic.gdx.Input.Buttons.RIGHT, com.badlogic.gdx.Input.Buttons.BACK, com.badlogic.gdx.Input.Buttons.FORWARD};
            check("五个键的按下 / 松开都收到了（共 10 个事件）", seen.size() == 10, seen.toString());
            for (int sdl = 1; sdl <= 5; sdl++) {
                String wantDown = "down " + want[sdl - 1], wantUp = "up " + want[sdl - 1];
                int at = (sdl - 1) * 2;
                boolean ok = seen.size() == 10 && seen.get(at).equals(wantDown) && seen.get(at + 1).equals(wantUp);
                check("SDL 的" + names[sdl - 1] + "（" + sdl + "）→ libGDX 的键号 " + want[sdl - 1] + "（按下、松开都是）", ok,
                        seen.size() == 10 ? seen.get(at) + " / " + seen.get(at + 1) : seen.toString());
            }
            pureFunctions(want);
        }

        /** 两个纯函数单独再核一遍（isButtonPressed 读的是 SDL 的掩码，塞事件造不出来，只能核它用的那个换算）。 */
        private void pureFunctions(int[] want) {
            try {
                for (int sdl = 1; sdl <= 5; sdl++) {
                    Object got = call("toGdxButton", sdl);
                    check("toGdxButton(" + sdl + ") = " + want[sdl - 1], got instanceof Integer i && i == want[sdl - 1], String.valueOf(got));
                }
                check("toGdxButton(0)、toGdxButton(6)（不存在的键）= -1", Integer.valueOf(-1).equals(call("toGdxButton", 0))
                        && Integer.valueOf(-1).equals(call("toGdxButton", 6)), "");
                // SDL 的掩码位：SDL_BUTTON_MASK(n) = 1 << (n - 1)——左=1、中=2、右=4、X1=8、X2=16
                int[] sdlMasks = {1, 4, 2, 8, 16};     // 按 libGDX 的键号：LEFT RIGHT MIDDLE BACK FORWARD
                for (int button = 0; button < 5; button++) {
                    Object got = call("toSdlMask", button);
                    check("isButtonPressed(" + button + ") 查的掩码位 = " + sdlMasks[button],
                            got instanceof Integer i && i == sdlMasks[button], String.valueOf(got));
                }
            } catch (Exception e) {
                check("SDL3Input 里有 toGdxButton(int) / toSdlMask(int) 两个换算", false, String.valueOf(e));
            }
        }

        // ---- InputProcessor：只记鼠标键，别的都不管 ----

        @Override
        public boolean touchDown(int screenX, int screenY, int pointer, int button) {
            seen.add("down " + button);
            return true;
        }

        @Override
        public boolean touchUp(int screenX, int screenY, int pointer, int button) {
            seen.add("up " + button);
            return true;
        }

        @Override
        public boolean touchCancelled(int screenX, int screenY, int pointer, int button) {
            return false;
        }

        @Override
        public boolean touchDragged(int screenX, int screenY, int pointer) {
            return false;
        }

        @Override
        public boolean mouseMoved(int screenX, int screenY) {
            return false;
        }

        @Override
        public boolean scrolled(float amountX, float amountY) {
            return false;
        }

        @Override
        public boolean keyDown(int keycode) {
            return false;
        }

        @Override
        public boolean keyUp(int keycode) {
            return false;
        }

        @Override
        public boolean keyTyped(char character) {
            return false;
        }
    }
}
