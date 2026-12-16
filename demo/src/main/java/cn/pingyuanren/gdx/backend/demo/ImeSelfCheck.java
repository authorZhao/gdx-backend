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
import cn.pingyuanren.gdx.backends.sdl3.SDL3Input;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.graphics.GL20;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLHints;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.system.MemoryUtil.memUTF8;

/**
 * 输入法那条路的无头自检（0.2.12 起）：窗口隐藏，核两样——
 * <ol>
 *   <li>配置里的 {@link SDL3ApplicationConfiguration.ImeImplementedUi} 真的到了 SDL 手里
 *       （{@code SDL_GetHint(SDL_IME_IMPLEMENTED_UI)}）。SDL 只认字串里有没有 {@code composition} / {@code candidates}，
 *       Windows 上只有写了 {@code composition} 才处理组合消息、才发 TextEditing；</li>
 *   <li>往 SDL 的队列里塞组合（TextEditing）和上屏（TextInput）事件——和真事件同一种结构、同一条路——
 *       应用那头从 {@link SDL3Input.Sdl3TextInputDelegate} 收到的是不是原样的文字、光标位置。</li>
 * </ol>
 *
 * <p>真输入法给不给组合串、给的组合串长什么样，这儿验不了（得人在机器前打拼音）：自检只管到后端这一段。</p>
 *
 * <p>用法：{@code ./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.ImeSelfCheck}（缺省的设置），
 * 加 {@code -Dsdl3.imeCheck=composition} 换成应用画组字文本的那种。每项打一行"{@code ：对，}"或"{@code ：不对，}"。</p>
 */
public final class ImeSelfCheck {

    private static final String TAG = "[Ime] ";
    private static int pass;
    private static int fail;

    private ImeSelfCheck() {
    }

    public static void main(String[] args) {
        boolean composition = "composition".equals(System.getProperty("sdl3.imeCheck"));
        SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
        config.setTitle("gdx-backend IME self check");
        config.setWindowedMode(320, 240);
        config.setInitialVisible(false);   // 窗口不出现在屏幕上
        config.setVSyncEnabled(false);
        config.setForegroundFPS(60);
        config.disableAudio(true);
        if (composition) {
            config.setImeImplementedUi(SDL3ApplicationConfiguration.ImeImplementedUi.COMPOSITION);
        }
        new SDL3Application(new Probe(composition), config);   // 主循环，Probe 自己会退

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

    private static final class Probe extends ApplicationAdapter implements InputProcessor {
        /** 从后端的口子上收到的，按先后：{@code "editing ni'hao 0 6"}、{@code "input 你好"}；{@code "typed 你"} 是 keyTyped 那一路。 */
        private final List<String> seen = new ArrayList<>();
        private final boolean composition;
        private int frame;
        private int windowId;
        private String hint;
        private ByteBuffer text;

        Probe(boolean composition) {
            this.composition = composition;
        }

        @Override
        public void create() {
            Gdx.input.setInputProcessor(this);
            windowId = ((SDL3Application) Gdx.app).getWindows().first().getWindowID();
            hint = SDLHints.SDL_GetHint(SDLHints.SDL_HINT_IME_IMPLEMENTED_UI);
            ((SDL3Input) Gdx.input).setTextInputDelegate(new SDL3Input.Sdl3TextInputDelegate() {
                @Override
                public void onTextInput(String text) {
                    seen.add("input " + text);
                }

                @Override
                public void onTextEditing(String composition, int start, int length) {
                    seen.add("editing " + composition + " " + start + " " + length);
                }
            });
        }

        @Override
        public void render() {
            Gdx.gl20.glClearColor(0.2f, 0.2f, 0.2f, 1f);
            Gdx.gl20.glClear(GL20.GL_COLOR_BUFFER_BIT);
            switch (frame++) {
                case 5 -> push();               // 等启动时的事都落定
                case 10 -> {                    // 队列里的这几帧已经派发给应用了
                    evaluate();
                    Gdx.app.exit();
                }
                default -> {
                }
            }
        }

        /** 组合中（拼音）、组合没了（空串）、上屏（汉字）。 */
        private void push() {
            // 事件还在 SDL 的队列里，文字得等它派发完再放：都留到 evaluate 以后
            text = memUTF8("ni'hao");
            empty = memUTF8("");
            pending = memUTF8("你好");
            editing(text, 0, 6);
            editing(empty, 0, 0);
            input(pending);
        }

        private ByteBuffer empty;
        private ByteBuffer pending;

        private void editing(ByteBuffer bytes, int start, int length) {
            SDL_Event ev = SDL_Event.calloc();
            try {
                ev.type(SDLEvents.SDL_EVENT_TEXT_EDITING);
                ev.edit().windowID(windowId).text(bytes).start(start).length(length);
                SDLEvents.SDL_PushEvent(ev);
            } finally {
                ev.free();
            }
        }

        private void input(ByteBuffer bytes) {
            SDL_Event ev = SDL_Event.calloc();
            try {
                ev.type(SDLEvents.SDL_EVENT_TEXT_INPUT);
                ev.text().windowID(windowId).text(bytes);
                SDLEvents.SDL_PushEvent(ev);
            } finally {
                ev.free();
            }
        }

        private void evaluate() {
            String want = composition ? "composition" : "none";
            check(composition ? "选了 COMPOSITION：SDL 手里的 SDL_IME_IMPLEMENTED_UI 是 composition"
                    : "缺省：SDL 手里的 SDL_IME_IMPLEMENTED_UI 是 none", want.equals(hint), String.valueOf(hint));
            check("组合中的文本从 onTextEditing 上来了（文字、光标位置、选区长度原样）", seen.contains("editing ni'hao 0 6"), seen.toString());
            check("组合结束的空串也上来了", seen.contains("editing  0 0"), seen.toString());
            check("上屏的文本从 onTextInput 上来了", seen.contains("input 你好"), seen.toString());
            check("上屏的文本同时一个字一个字地从 keyTyped 进了输入处理器", seen.contains("typed 你") && seen.contains("typed 好"), seen.toString());
            memFree(text);
            memFree(empty);
            memFree(pending);
        }

        // ---- InputProcessor：只记打出来的字 ----

        @Override
        public boolean keyTyped(char character) {
            seen.add("typed " + character);
            return true;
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
        public boolean touchDown(int screenX, int screenY, int pointer, int button) {
            return false;
        }

        @Override
        public boolean touchUp(int screenX, int screenY, int pointer, int button) {
            return false;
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
    }
}
