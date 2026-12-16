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

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.InputEventQueue;
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.graphics.Cursor;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.glutils.HdpiMode;
import com.badlogic.gdx.utils.IntIntMap;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLScancode;

import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.sdl.SDLEvents.*;
import static org.lwjgl.sdl.SDLScancode.*;
import static org.lwjgl.sdl.SDLMouse.*;

/**
 * {@link Input} 的 SDL3 实现（分发时序对齐官方 {@code DefaultLwjgl3Input}：
 * 事件先入 {@link InputEventQueue}，每帧 {@code update()} 时 drain 到 processor）。
 *
 * <p>SDL3 扩展：IME 组合输入事件经 {@link Sdl3TextInputDelegate} 上抛
 * （GLFW 后端无组合事件的短板）。</p>
 */
public class SDL3Input implements Input {

    /** IME/文本输入扩展回调：组合中间态与提交结果（标准 keyTyped 之外的补充通道）。 */
    public interface Sdl3TextInputDelegate {
        default void onTextInput(String text) {
        }

        /** 输入法组合中（composition 变化、光标 start、选区 length，-1 表示整段）。 */
        default void onTextEditing(String composition, int start, int length) {
        }
    }

    private final SDL3Window window;

    private InputProcessor processor;
    final InputEventQueue eventQueue = new InputEventQueue();

    // 键盘状态（按 gdx keycode 索引，对齐官方）
    private final boolean[] pressedKeys = new boolean[Input.Keys.MAX_KEYCODE + 1];
    private final boolean[] justPressedKeys = new boolean[Input.Keys.MAX_KEYCODE + 1];
    private int pressedKeyCount;
    private boolean keyJustPressed;
    private char lastCharacter;

    // scancode <-> gdx key 映射
    private final IntIntMap sdlToGdxKey = new IntIntMap();
    private final Map<Integer, Integer> gdxToSdlKey = new HashMap<>();
    private final boolean[] sdlPressed = new boolean[512]; // 按 scancode 索引

    // 鼠标状态
    private int mouseX, mouseY;
    private int logicalMouseX, logicalMouseY;
    private int deltaX, deltaY;
    private int mousePressed;
    private final boolean[] justPressedButtons = new boolean[5];
    private boolean justTouched;

    private final IntIntMap caughtKeys = new IntIntMap();
    private Sdl3TextInputDelegate textDelegate;

    SDL3Input(SDL3Window window) {
        this.window = window;
        buildKeymap();
        windowHandleChanged();
    }

    void windowHandleChanged() {
        resetPollingStates();
        // SDL3 需要 StartTextInput 才会派发 TEXT_INPUT / TEXT_EDITING（IME）事件
        SDLKeyboard.SDL_StartTextInput(window.getWindowHandle());
    }

    // ------------------------------------------------------------------
    // 事件处理（由 SDL3Application 主循环在排空事件队列时调用）
    // ------------------------------------------------------------------

    void handleEvent(SDL_Event event) {
        switch (event.type()) {
            case SDL_EVENT_KEY_DOWN:
            case SDL_EVENT_KEY_UP:
                keyEvent(event.key());
                break;
            case SDL_EVENT_TEXT_INPUT: {
                String text = event.text().textString();
                if (text == null || text.isEmpty()) break;
                lastCharacter = text.charAt(0);
                window.getGraphics().requestRendering();
                for (int i = 0; i < text.length(); i++) {
                    eventQueue.keyTyped(text.charAt(i), System.nanoTime());
                }
                if (textDelegate != null) textDelegate.onTextInput(text);
                break;
            }
            case SDL_EVENT_TEXT_EDITING: {
                var edit = event.edit();
                if (textDelegate != null) {
                    textDelegate.onTextEditing(edit.textString(), edit.start(), edit.length());
                }
                break;
            }
            case SDL_EVENT_MOUSE_MOTION:
                cursorPosEvent(event.motion().x(), event.motion().y());
                break;
            case SDL_EVENT_MOUSE_BUTTON_DOWN:
            case SDL_EVENT_MOUSE_BUTTON_UP:
                mouseButtonEvent(event.button());
                break;
            case SDL_EVENT_MOUSE_WHEEL: {
                var wheel = event.wheel();
                float amountX = -wheel.x();
                float amountY = -wheel.y();
                if (wheel.direction() == SDL_MOUSEWHEEL_FLIPPED) {
                    amountX = -amountX;
                    amountY = -amountY;
                }
                window.getGraphics().requestRendering();
                eventQueue.scrolled(amountX, amountY, System.nanoTime());
                break;
            }
            default:
                break;
        }
    }

    private void keyEvent(org.lwjgl.sdl.SDL_KeyboardEvent key) {
        int scancode = key.scancode();
        if (scancode < 0 || scancode >= sdlPressed.length) return;
        boolean down = key.down();
        sdlPressed[scancode] = down;
        int gdxKey = toGdxKey(scancode);

        if (down) {
            // SDL 的 repeat 事件：官方 GLFW REPEAT 语义为重发 keyTyped(lastCharacter)
            if (key.repeat()) {
                if (lastCharacter != 0) {
                    window.getGraphics().requestRendering();
                    eventQueue.keyTyped(lastCharacter, System.nanoTime());
                }
                return;
            }
            // 新按下了一个键：上一个字符作废。它只属于刚才那个字符键的自动重复——接下来按的要是退格 / 方向键，
            // 按住时 SDL 发来的 repeat 事件不能把上一个字符再打出来（输入法组合中按住某个键也一样）。
            // 官方 lwjgl3 后端每次 PRESS 也是先清零，字符到了再由字符回调设回去；SDL 这边是随后的 TEXT_INPUT 设。
            lastCharacter = 0;
            if (gdxKey != Input.Keys.UNKNOWN) {
                pressedKeys[gdxKey] = true;
                pressedKeyCount++;
                keyJustPressed = true;
                justPressedKeys[gdxKey] = true;
            }
            window.getGraphics().requestRendering();
            if (gdxKey != Input.Keys.UNKNOWN) eventQueue.keyDown(gdxKey, System.nanoTime());
        } else {
            if (gdxKey != Input.Keys.UNKNOWN) {
                pressedKeys[gdxKey] = false;
                pressedKeyCount = Math.max(0, pressedKeyCount - 1);
            }
            window.getGraphics().requestRendering();
            if (gdxKey != Input.Keys.UNKNOWN) eventQueue.keyUp(gdxKey, System.nanoTime());
        }
    }

    private void cursorPosEvent(float x, float y) {
        int newX = (int) x;
        int newY = (int) y;
        deltaX = newX - logicalMouseX;
        deltaY = newY - logicalMouseY;
        mouseX = logicalMouseX = newX;
        mouseY = logicalMouseY = newY;

        if (window.getConfig().hdpiMode == HdpiMode.Pixels) {
            float xScale = window.getGraphics().getBackBufferWidth() / (float) window.getGraphics().getLogicalWidth();
            float yScale = window.getGraphics().getBackBufferHeight() / (float) window.getGraphics().getLogicalHeight();
            deltaX = (int) (deltaX * xScale);
            deltaY = (int) (deltaY * yScale);
            mouseX = (int) (mouseX * xScale);
            mouseY = (int) (mouseY * yScale);
        }

        window.getGraphics().requestRendering();
        long time = System.nanoTime();
        if (mousePressed > 0) {
            eventQueue.touchDragged(mouseX, mouseY, 0, time);
        } else {
            eventQueue.mouseMoved(mouseX, mouseY, time);
        }
    }

    private void mouseButtonEvent(org.lwjgl.sdl.SDL_MouseButtonEvent button) {
        int gdxButton = toGdxButton(button.button());
        if (gdxButton == -1) return;

        long time = System.nanoTime();
        if (button.down()) {
            mousePressed++;
            justTouched = true;
            justPressedButtons[gdxButton] = true;
            window.getGraphics().requestRendering();
            // IME 定位默认跟随：点击处即输入光标区（候选窗/组合窗跟随点击点；
            // 业务要精确跟随 TextField 光标可随时调 setTextInputRectangle 覆盖）
            setTextInputRectangle(mouseX - 2, mouseY - 20, 4, 22);
            eventQueue.touchDown(mouseX, mouseY, 0, gdxButton, time);
        } else {
            mousePressed = Math.max(0, mousePressed - 1);
            window.getGraphics().requestRendering();
            eventQueue.touchUp(mouseX, mouseY, 0, gdxButton, time);
        }
    }

    /**
     * SDL 的鼠标键编号 → libGDX 的 {@link Input.Buttons}。<b>两边的顺序不一样</b>：SDL 是 左=1 中=2 右=3 X1=4 X2=5，
     * libGDX 是 LEFT=0 RIGHT=1 MIDDLE=2 BACK=3 FORWARD=4。
     * 以前是直接减一（注释里把 libGDX 的顺序记成了"左 中 右"），真右键到了应用那儿成了 MIDDLE、中键成了 RIGHT——
     * gdx-md 的右键菜单在真窗口里按了没反应，就是这个（{@code MouseButtonSelfCheck} 盯着）。
     *
     * @return 不认识的键是 -1
     */
    private static int toGdxButton(int sdlButton) {
        return switch (sdlButton) {
            case 1 -> Input.Buttons.LEFT;
            case 2 -> Input.Buttons.MIDDLE;
            case 3 -> Input.Buttons.RIGHT;
            case 4 -> Input.Buttons.BACK;
            case 5 -> Input.Buttons.FORWARD;
            default -> -1;
        };
    }

    /**
     * 反过来：libGDX 的键 → SDL 鼠标状态掩码里对应的那一位（{@code SDL_BUTTON_MASK(n) = 1 << (n - 1)}：左=1、中=2、右=4、X1=8、X2=16）。
     *
     * @return 不认识的键是 0（哪一位都不对，{@link #isButtonPressed} 就是 false）
     */
    private static int toSdlMask(int gdxButton) {
        return switch (gdxButton) {
            case Input.Buttons.LEFT -> 1 << 0;
            case Input.Buttons.RIGHT -> 1 << 2;
            case Input.Buttons.MIDDLE -> 1 << 1;
            case Input.Buttons.BACK -> 1 << 3;
            case Input.Buttons.FORWARD -> 1 << 4;
            default -> 0;
        };
    }

    // ------------------------------------------------------------------
    // 帧驱动（对齐官方 update/prepareNext/resetPollingStates）
    // ------------------------------------------------------------------

    void resetPollingStates() {
        justTouched = false;
        keyJustPressed = false;
        java.util.Arrays.fill(justPressedKeys, false);
        java.util.Arrays.fill(justPressedButtons, false);
        eventQueue.drain(null);
    }

    void update() {
        eventQueue.drain(processor);
    }

    void prepareNext() {
        if (justTouched) {
            justTouched = false;
            java.util.Arrays.fill(justPressedButtons, false);
        }
        if (keyJustPressed) {
            keyJustPressed = false;
            java.util.Arrays.fill(justPressedKeys, false);
        }
        deltaX = 0;
        deltaY = 0;
    }

    // ------------------------------------------------------------------
    // Input 接口
    // ------------------------------------------------------------------

    @Override
    public float getAccelerometerX() {
        return 0;
    }

    @Override
    public float getAccelerometerY() {
        return 0;
    }

    @Override
    public float getAccelerometerZ() {
        return 0;
    }

    @Override
    public float getGyroscopeX() {
        return 0;
    }

    @Override
    public float getGyroscopeY() {
        return 0;
    }

    @Override
    public float getGyroscopeZ() {
        return 0;
    }

    @Override
    public int getMaxPointers() {
        return 1;
    }

    @Override
    public int getX() {
        return mouseX;
    }

    @Override
    public int getX(int pointer) {
        return pointer == 0 ? mouseX : 0;
    }

    @Override
    public int getDeltaX() {
        return deltaX;
    }

    @Override
    public int getDeltaX(int pointer) {
        return pointer == 0 ? deltaX : 0;
    }

    @Override
    public int getY() {
        return mouseY;
    }

    @Override
    public int getY(int pointer) {
        return pointer == 0 ? mouseY : 0;
    }

    @Override
    public int getDeltaY() {
        return pointerY(deltaY);
    }

    @Override
    public int getDeltaY(int pointer) {
        return pointerY(pointer == 0 ? deltaY : 0);
    }

    private int pointerY(int delta) {
        return delta;
    }

    @Override
    public boolean isTouched() {
        return mousePressed > 0;
    }

    @Override
    public boolean justTouched() {
        return justTouched;
    }

    @Override
    public boolean isTouched(int pointer) {
        return pointer == 0 && isTouched();
    }

    @Override
    public float getPressure() {
        return isTouched() ? 1f : 0f;
    }

    @Override
    public float getPressure(int pointer) {
        return pointer == 0 ? getPressure() : 0f;
    }

    @Override
    public boolean isButtonPressed(int button) {
        return SDLMouse.SDL_GetWindowRelativeMouseMode(window.getWindowHandle())
                ? false : checkButtonMask(button);
    }

    private boolean checkButtonMask(int button) {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var x = stack.mallocFloat(1);
            var y = stack.mallocFloat(1);
            int mask = SDLMouse.SDL_GetMouseState(x, y);
            return (mask & toSdlMask(button)) != 0;
        }
    }

    @Override
    public boolean isButtonJustPressed(int button) {
        if (button < 0 || button >= justPressedButtons.length) return false;
        return justPressedButtons[button];
    }

    @Override
    public boolean isKeyPressed(int key) {
        if (key == Input.Keys.ANY_KEY) {
            return pressedKeyCount > 0;
        }
        if (key < 0 || key >= Input.Keys.MAX_KEYCODE) {
            // 未映射的键：按 SDL 键盘状态查询
            Integer scancode = gdxToSdlKey.get(key);
            return scancode != null && sdlPressed[scancode];
        }
        return pressedKeys[key];
    }

    @Override
    public boolean isKeyJustPressed(int key) {
        if (key == Input.Keys.ANY_KEY) {
            return keyJustPressed;
        }
        if (key < 0 || key >= justPressedKeys.length) return false;
        return justPressedKeys[key];
    }

    @Override
    public void getTextInput(final TextInputListener listener, String title, String text, String hint) {
        getTextInput(listener, title, text, hint, OnscreenKeyboardType.Default);
    }

    /**
     * 这个后端<b>没有</b>"弹一个框输文字"。官方 lwjgl3 后端在这儿弹 Swing 的输入框——AWT / Swing 会整个进
     * native-image 打的包（exe 目录里跟着来 awt.dll、jawt.dll，还有一串 java.desktop 的类），所以去掉了
     * （{@code sdl3 的 noDesktopCheck} 盯着）。文字输入走 SDL 的 TEXT_INPUT 事件、一直是开着的（见
     * {@link #windowHandleChanged}）；要"单行输入框"的应用自己画。
     * <p>
     * 按 libGDX 的约定，listener 是在渲染线程上调的、不当场调：这儿挪到下一帧，回调的是"取消了"。
     */
    @Override
    public void getTextInput(final TextInputListener listener, String title, String text, String hint,
                             OnscreenKeyboardType keyboardType) {
        if (!warnedNoDialog) {
            warnedNoDialog = true;
            if (Gdx.app != null) {
                Gdx.app.log("SDL3Input", "getTextInput：这个后端没有文字输入框（为了不让 AWT / Swing 进 native-image 的包），按「取消」回调。标题「"
                        + title + "」");
            }
        }
        if (Gdx.app != null) {
            // 走应用那一层的队列：排着它会把空闲着的主循环叫醒；窗口自己的队列要等下一个事件才动
            Gdx.app.postRunnable(listener::canceled);
        } else {
            listener.canceled();
        }
    }

    /** "没有文字输入框"这件事只说一遍（调用方多半不会调它；真调了，日志里能查到为什么没反应）。 */
    private boolean warnedNoDialog;

    @Override
    public void setOnscreenKeyboardVisible(boolean visible) {
        // 桌面平台无屏幕键盘；文本输入事件流由 SDL_StartTextInput 常开管理
    }

    @Override
    public void setOnscreenKeyboardVisible(boolean visible, OnscreenKeyboardType type) {
        setOnscreenKeyboardVisible(visible);
    }

    @Override
    public void openTextInputField(com.badlogic.gdx.input.NativeInputConfiguration configuration) {
        SDLKeyboard.SDL_StartTextInput(window.getWindowHandle());
    }

    @Override
    public void setKeyboardHeightObserver(KeyboardHeightObserver observer) {
        // 桌面平台无软键盘高度
    }

    @Override
    public void vibrate(int milliseconds) {
    }

    @Override
    public void vibrate(int milliseconds, boolean fallback) {
    }

    @Override
    public void vibrate(int milliseconds, int amplitude, boolean fallback) {
    }

    @Override
    public void vibrate(VibrationType vibrationType) {
    }

    @Override
    public float getAzimuth() {
        return 0;
    }

    @Override
    public float getPitch() {
        return 0;
    }

    @Override
    public float getRoll() {
        return 0;
    }

    @Override
    public void getRotationMatrix(float[] matrix) {
    }

    @Override
    public long getCurrentEventTime() {
        return eventQueue.getCurrentEventTime();
    }

    @Override
    public void setCatchKey(int keycode, boolean catchKey) {
        // 对齐官方：仅记录，桌面无系统返回键消费
        if (catchKey) {
            caughtKeys.put(keycode, 1);
        } else {
            caughtKeys.remove(keycode, 0);
        }
    }

    @Override
    public boolean isCatchKey(int keycode) {
        return caughtKeys.containsKey(keycode);
    }

    @Override
    public void setInputProcessor(InputProcessor processor) {
        this.processor = processor;
    }

    @Override
    public InputProcessor getInputProcessor() {
        return processor;
    }

    @Override
    public boolean isPeripheralAvailable(Peripheral peripheral) {
        return peripheral == Peripheral.HardwareKeyboard;
    }

    @Override
    public int getRotation() {
        return 0;
    }

    @Override
    public Orientation getNativeOrientation() {
        return Orientation.Landscape;
    }

    @Override
    public void setCursorCatched(boolean catched) {
        // 相对鼠标模式（SDL3 自动隐藏光标并独占指针）
        SDLMouse.SDL_SetWindowRelativeMouseMode(window.getWindowHandle(), catched);
    }

    @Override
    public boolean isCursorCatched() {
        return SDLMouse.SDL_GetWindowRelativeMouseMode(window.getWindowHandle());
    }

    @Override
    public void setCursorPosition(int x, int y) {
        SDLMouse.SDL_WarpMouseInWindow(window.getWindowHandle(), x, y);
    }

    /** libgdx 1.14 起 Input 接口移除光标 API（移交 Graphics），以下为 SDL3 后端扩展方法。 */
    public Cursor newCursor(Pixmap pixmap, int xHotspot, int yHotspot) {
        return SDL3Cursor.pixmapCursor(pixmap, xHotspot, yHotspot);
    }

    public void setCursor(Cursor cursor) {
        if (cursor instanceof SDL3Cursor) {
            ((SDL3Cursor) cursor).set();
        } else if (cursor == null) {
            SDLMouse.SDL_SetCursor(0);
        }
    }

    public void setSystemCursor(Cursor.SystemCursor systemCursor) {
        SDL3Cursor cursor = SDL3Cursor.setSystemCursor(systemCursor);
        if (cursor != null) cursor.set();
    }

    void dispose() {
        // 现无 per-input 原生资源
    }

    // ------------------------------------------------------------------
    // SDL3 扩展：IME / 文本输入控制
    // ------------------------------------------------------------------

    /** 注册 IME/文本输入扩展回调（可传 null 移除）。 */
    public void setTextInputDelegate(Sdl3TextInputDelegate delegate) {
        this.textDelegate = delegate;
    }

    /** 开/关文本输入（关闭后不再产生 TEXT_INPUT / TEXT_EDITING 与 IME 候选窗）。 */
    public void setTextInputEnabled(boolean enabled) {
        if (enabled) SDLKeyboard.SDL_StartTextInput(window.getWindowHandle());
        else SDLKeyboard.SDL_StopTextInput(window.getWindowHandle());
    }

    public boolean isTextInputActive() {
        return SDLKeyboard.SDL_TextInputActive(window.getWindowHandle());
    }

    /** 设置输入法候选窗跟随区域（窗口逻辑坐标，左上原点向下）。 */
    public void setTextInputRectangle(int x, int y, int width, int height) {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var rect = org.lwjgl.sdl.SDL_Rect.malloc(stack).set(x, y, width, height);
            SDLKeyboard.nSDL_SetTextInputArea(window.getWindowHandle(), rect.address(), 0);
        }
    }

    // ------------------------------------------------------------------
    // scancode -> gdx key 映射表
    // ------------------------------------------------------------------

    private int toGdxKey(int scancode) {
        int mapped = sdlToGdxKey.get(scancode, -1);
        return mapped == -1 ? Input.Keys.UNKNOWN : mapped;
    }

    private void map(int scancode, int gdxKey) {
        sdlToGdxKey.put(scancode, gdxKey);
        gdxToSdlKey.put(gdxKey, scancode);
    }

    private void buildKeymap() {
        map(SDL_SCANCODE_A, Input.Keys.A);
        map(SDL_SCANCODE_B, Input.Keys.B);
        map(SDL_SCANCODE_C, Input.Keys.C);
        map(SDL_SCANCODE_D, Input.Keys.D);
        map(SDL_SCANCODE_E, Input.Keys.E);
        map(SDL_SCANCODE_F, Input.Keys.F);
        map(SDL_SCANCODE_G, Input.Keys.G);
        map(SDL_SCANCODE_H, Input.Keys.H);
        map(SDL_SCANCODE_I, Input.Keys.I);
        map(SDL_SCANCODE_J, Input.Keys.J);
        map(SDL_SCANCODE_K, Input.Keys.K);
        map(SDL_SCANCODE_L, Input.Keys.L);
        map(SDL_SCANCODE_M, Input.Keys.M);
        map(SDL_SCANCODE_N, Input.Keys.N);
        map(SDL_SCANCODE_O, Input.Keys.O);
        map(SDL_SCANCODE_P, Input.Keys.P);
        map(SDL_SCANCODE_Q, Input.Keys.Q);
        map(SDL_SCANCODE_R, Input.Keys.R);
        map(SDL_SCANCODE_S, Input.Keys.S);
        map(SDL_SCANCODE_T, Input.Keys.T);
        map(SDL_SCANCODE_U, Input.Keys.U);
        map(SDL_SCANCODE_V, Input.Keys.V);
        map(SDL_SCANCODE_W, Input.Keys.W);
        map(SDL_SCANCODE_X, Input.Keys.X);
        map(SDL_SCANCODE_Y, Input.Keys.Y);
        map(SDL_SCANCODE_Z, Input.Keys.Z);
        map(SDL_SCANCODE_0, Input.Keys.NUM_0);
        map(SDL_SCANCODE_1, Input.Keys.NUM_1);
        map(SDL_SCANCODE_2, Input.Keys.NUM_2);
        map(SDL_SCANCODE_3, Input.Keys.NUM_3);
        map(SDL_SCANCODE_4, Input.Keys.NUM_4);
        map(SDL_SCANCODE_5, Input.Keys.NUM_5);
        map(SDL_SCANCODE_6, Input.Keys.NUM_6);
        map(SDL_SCANCODE_7, Input.Keys.NUM_7);
        map(SDL_SCANCODE_8, Input.Keys.NUM_8);
        map(SDL_SCANCODE_9, Input.Keys.NUM_9);
        map(SDL_SCANCODE_RETURN, Input.Keys.ENTER);
        map(SDL_SCANCODE_ESCAPE, Input.Keys.ESCAPE);
        map(SDL_SCANCODE_BACKSPACE, Input.Keys.BACKSPACE);
        map(SDL_SCANCODE_TAB, Input.Keys.TAB);
        map(SDL_SCANCODE_SPACE, Input.Keys.SPACE);
        map(SDL_SCANCODE_MINUS, Input.Keys.MINUS);
        map(SDL_SCANCODE_EQUALS, Input.Keys.EQUALS);
        map(SDL_SCANCODE_LEFTBRACKET, Input.Keys.LEFT_BRACKET);
        map(SDL_SCANCODE_RIGHTBRACKET, Input.Keys.RIGHT_BRACKET);
        map(SDL_SCANCODE_BACKSLASH, Input.Keys.BACKSLASH);
        map(SDL_SCANCODE_NONUSHASH, Input.Keys.POUND);
        map(SDL_SCANCODE_SEMICOLON, Input.Keys.SEMICOLON);
        map(SDL_SCANCODE_APOSTROPHE, Input.Keys.APOSTROPHE);
        map(SDL_SCANCODE_GRAVE, Input.Keys.GRAVE);
        map(SDL_SCANCODE_COMMA, Input.Keys.COMMA);
        map(SDL_SCANCODE_PERIOD, Input.Keys.PERIOD);
        map(SDL_SCANCODE_SLASH, Input.Keys.SLASH);
        map(SDL_SCANCODE_INSERT, Input.Keys.INSERT);
        map(SDL_SCANCODE_HOME, Input.Keys.HOME);
        map(SDL_SCANCODE_PAGEUP, Input.Keys.PAGE_UP);
        map(SDL_SCANCODE_DELETE, Input.Keys.FORWARD_DEL);
        map(SDL_SCANCODE_END, Input.Keys.END);
        map(SDL_SCANCODE_PAGEDOWN, Input.Keys.PAGE_DOWN);
        map(SDL_SCANCODE_RIGHT, Input.Keys.RIGHT);
        map(SDL_SCANCODE_LEFT, Input.Keys.LEFT);
        map(SDL_SCANCODE_DOWN, Input.Keys.DOWN);
        map(SDL_SCANCODE_UP, Input.Keys.UP);
        map(SDL_SCANCODE_LCTRL, Input.Keys.CONTROL_LEFT);
        map(SDL_SCANCODE_LSHIFT, Input.Keys.SHIFT_LEFT);
        map(SDL_SCANCODE_LALT, Input.Keys.ALT_LEFT);
        map(SDL_SCANCODE_LGUI, Input.Keys.SYM);
        map(SDL_SCANCODE_RCTRL, Input.Keys.CONTROL_RIGHT);
        map(SDL_SCANCODE_RSHIFT, Input.Keys.SHIFT_RIGHT);
        map(SDL_SCANCODE_RALT, Input.Keys.ALT_RIGHT);
        map(SDL_SCANCODE_RGUI, Input.Keys.SYM);
        map(SDL_SCANCODE_KP_DIVIDE, Input.Keys.NUMPAD_DIVIDE);
        map(SDL_SCANCODE_KP_MULTIPLY, Input.Keys.NUMPAD_MULTIPLY);
        map(SDL_SCANCODE_KP_MINUS, Input.Keys.NUMPAD_SUBTRACT);
        map(SDL_SCANCODE_KP_PLUS, Input.Keys.NUMPAD_ADD);
        map(SDL_SCANCODE_KP_ENTER, Input.Keys.NUMPAD_ENTER);
        map(SDL_SCANCODE_KP_1, Input.Keys.NUMPAD_1);
        map(SDL_SCANCODE_KP_2, Input.Keys.NUMPAD_2);
        map(SDL_SCANCODE_KP_3, Input.Keys.NUMPAD_3);
        map(SDL_SCANCODE_KP_4, Input.Keys.NUMPAD_4);
        map(SDL_SCANCODE_KP_5, Input.Keys.NUMPAD_5);
        map(SDL_SCANCODE_KP_6, Input.Keys.NUMPAD_6);
        map(SDL_SCANCODE_KP_7, Input.Keys.NUMPAD_7);
        map(SDL_SCANCODE_KP_8, Input.Keys.NUMPAD_8);
        map(SDL_SCANCODE_KP_9, Input.Keys.NUMPAD_9);
        map(SDL_SCANCODE_KP_0, Input.Keys.NUMPAD_0);
        map(SDL_SCANCODE_KP_PERIOD, Input.Keys.NUMPAD_DOT);
        map(SDL_SCANCODE_KP_COMMA, Input.Keys.NUMPAD_COMMA);
        map(SDL_SCANCODE_KP_EQUALS, Input.Keys.NUMPAD_EQUALS);
        map(SDL_SCANCODE_KP_LEFTPAREN, Input.Keys.NUMPAD_LEFT_PAREN);
        map(SDL_SCANCODE_KP_RIGHTPAREN, Input.Keys.NUMPAD_RIGHT_PAREN);
        map(SDL_SCANCODE_CAPSLOCK, Input.Keys.CAPS_LOCK);
        map(SDL_SCANCODE_NUMLOCKCLEAR, Input.Keys.NUM_LOCK);
        map(SDL_SCANCODE_SCROLLLOCK, Input.Keys.SCROLL_LOCK);
        map(SDL_SCANCODE_PRINTSCREEN, Input.Keys.PRINT_SCREEN);
        map(SDL_SCANCODE_PAUSE, Input.Keys.PAUSE);
        // F1-F24（含边角功能键，对齐官方 GLFW 映射覆盖面）
        for (int i = 1; i <= 24; i++) {
            try {
                map(SDLScancode.class.getField("SDL_SCANCODE_F" + i).getInt(null),
                        Input.Keys.class.getField("F" + i).getInt(null));
            } catch (NoSuchFieldException e) {
                break; // 键位表到头了
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
