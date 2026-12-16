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
import com.badlogic.gdx.Input;
import com.badlogic.gdx.InputProcessor;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.glutils.ShapeRenderer;
import com.badlogic.gdx.files.FileHandle;

/**
 * SDL3 后端综合测试：
 * <ul>
 *   <li>窗口创建 + GL 上下文 + ShapeRenderer 旋转三角形</li>
 *   <li><b>窗口 icon</b>：程序化 Pixmap 直接设置 + PNG 文件路径两路 API</li>
 *   <li><b>中文渲染</b>：freetype + 系统字体（缺字动态加载，无需字体资产）</li>
 *   <li><b>IME</b>：组合输入（preedit）实时显示在窗口内 + 控制台打印（带码点）</li>
 *   <li>键鼠/滚轮事件打印；ESC 退出；N 开第二窗口；C 切非连续渲染；F11 全屏</li>
 *   <li>{@code -Dsdl3.autoExitSeconds=N} 自动退出（无头冒烟）</li>
 * </ul>
 */
public class Sdl3DemoLauncher extends ApplicationAdapter implements InputProcessor {

    private ShapeRenderer shapes;
    private OrthographicCamera shapeCamera; // y 向下，与指针坐标一致
    private OrthographicCamera fontCamera;  // y 向上，BitmapFont 标准
    private SpriteBatch batch;
    private BitmapFont font;
    private GuiPanel guiPanel;
    private float elapsed;
    private long createdAt;
    private static final float AUTO_EXIT_SECONDS = Float.parseFloat(
            System.getProperty("sdl3.autoExitSeconds", "0"));
    // 全屏切换自动复现：-Dsdl3.testFullscreen=true（配合 autoExitSeconds 使用）
    private static final boolean TEST_FULLSCREEN =
            Boolean.parseBoolean(System.getProperty("sdl3.testFullscreen", "false"));
    // 多窗口自动复现：-Dsdl3.testMultiWindow=true（90 帧开子窗、330 帧关子窗，验证主窗恢复渲染）
    private static final boolean TEST_MULTI_WINDOW =
            Boolean.parseBoolean(System.getProperty("sdl3.testMultiWindow", "false"));
    // 文件对话框自动验证：-Dsdl3.testDialog=true（1.5 秒后自动弹打开对话框，配合 autoExitSeconds）
    private static final boolean TEST_DIALOG =
            Boolean.parseBoolean(System.getProperty("sdl3.testDialog", "false"));
    // 生命周期自动验证：-Dsdl3.testLifecycle=true（90 帧最小化→pause、300 帧恢复→resume）
    private static final boolean TEST_LIFECYCLE =
            Boolean.parseBoolean(System.getProperty("sdl3.testLifecycle", "false"));
    private static int frameCount;

    // 中文输入状态（IME）
    private final StringBuilder committed = new StringBuilder();
    private String composition = "";
    private boolean decorated = true;
    private boolean gameFullscreen;

    public static void main(String[] args) {
        SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
        config.setTitle("gdx-backend-sdl3 demo");
        config.setWindowedMode(800, 600);
        config.setVSyncEnabled(true);
        config.setAutoIconify(false);
        config.setForegroundFPS(60);
        config.setLiveResizeRendering(true);
        // GL 版本协商测试：-Dsdl3.gl=30/31/32 切换 GL core 上下文
        String gl = System.getProperty("sdl3.gl", "20");
        switch (gl) {
            case "30" -> config.useGL(SDL3ApplicationConfiguration.GLEmulation.GL30);
            case "31" -> config.useGL(SDL3ApplicationConfiguration.GLEmulation.GL31);
            case "32" -> config.useGL(SDL3ApplicationConfiguration.GLEmulation.GL32);
            default -> config.useGL(SDL3ApplicationConfiguration.GLEmulation.GL20);
        }
        // IME 界面实现：-Dsdl3.imeUi=os（系统原生，默认）/ sdl（SDL 自绘）/ app（应用自绘）
        String imeUi = System.getProperty("sdl3.imeUi", "os");
        switch (imeUi) {
            case "sdl" -> config.setImeImplementedUi(SDL3ApplicationConfiguration.ImeImplementedUi.SDL);
            case "app" -> config.setImeImplementedUi(SDL3ApplicationConfiguration.ImeImplementedUi.APP);
            default -> config.setImeImplementedUi(SDL3ApplicationConfiguration.ImeImplementedUi.OS);
        }
        // 窗口图标（标准用法：启动配置，多尺寸 Internal 资源；资源在 demo/src/main/resources）
        config.setWindowIcon(com.badlogic.gdx.Files.FileType.Internal, "icon32.png", "icon48.png");
        // 窗口级拖放：往窗口里拖文件，路径打印到控制台
        config.setWindowListener(new cn.pingyuanren.gdx.backends.sdl3.SDL3WindowListener() {
            @Override
            public void created(cn.pingyuanren.gdx.backends.sdl3.SDL3Window window) {
            }

            @Override
            public void iconified(boolean isIconified) {
                System.out.println("[main] iconified=" + isIconified);
            }

            @Override
            public void maximized(boolean isMaximized) {
                System.out.println("[main] maximized=" + isMaximized);
            }

            @Override
            public void focusLost() {
            }

            @Override
            public void focusGained() {
            }

            @Override
            public boolean closeRequested() {
                return true;
            }

            @Override
            public void filesDropped(String[] files) {
                System.out.println("[main] files dropped: " + java.util.Arrays.toString(files));
            }

            @Override
            public void refreshRequested() {
            }
        });
        // autoIconify 对照测试：-Dsdl3.autoIconify=false 关闭（默认开）
        config.setAutoIconify(Boolean.parseBoolean(System.getProperty("sdl3.autoIconify", "true")));
        // 音频线程二分实验：-Dsdl3.disableAudio=true 禁 OpenAL（换 MockAudio）
        config.disableAudio(Boolean.parseBoolean(System.getProperty("sdl3.disableAudio", "false")));
        new SDL3Application(new Sdl3DemoLauncher(), config);
    }

    @Override
    public void create() {
        createdAt = System.currentTimeMillis();
        shapes = new ShapeRenderer();
        shapeCamera = new OrthographicCamera();
        fontCamera = new OrthographicCamera();
        batch = new SpriteBatch();
        font = createChineseFont();

        // scene2d GUI 组件面板（stage 优先处理输入，本类作为第二处理器）
        guiPanel = new GuiPanel(font);
        Gdx.input.setInputProcessor(new com.badlogic.gdx.InputMultiplexer(guiPanel.getStage(), this));

        if (TEST_DIALOG) {
            // 渲染线程（主线程）调用路径——与 java-decompile 菜单触发同场景，
            // 验证主线程等待期间的消息泵（防 Win32 跨线程模态死锁）
            Gdx.app.postRunnable(() -> {
                System.out.println("[dlg] showing open dialog (main thread)...");
                var windows = ((SDL3Application) Gdx.app).getWindows();
                long handle = windows.size > 0 ? windows.first().getWindowHandle() : 0;
                String path = cn.pingyuanren.gdx.backends.sdl3.Sdl3FileDialog.openFile(handle, "png", "jar");
                System.out.println("[dlg] result = " + path);
            });
        }

        if (Gdx.input instanceof cn.pingyuanren.gdx.backends.sdl3.SDL3Input sdl3Input) {
            // IME 候选窗跟随：把输入区域定位到 composing 行（y-down 坐标，高约 26px）
            sdl3Input.setTextInputRectangle(16, 44, Gdx.graphics.getWidth() - 32, 26);
            // IME 组合输入：preedit 实时显示 + 提交文本追加（窗口内中文渲染）
            sdl3Input.setTextInputDelegate(new cn.pingyuanren.gdx.backends.sdl3.SDL3Input.Sdl3TextInputDelegate() {
                @Override
                public void onTextInput(String text) {
                    committed.append(text);
                    printCodepoints("committed", text);
                    if (committed.length() > 60) committed.delete(0, committed.length() - 60);
                }

                @Override
                public void onTextEditing(String comp, int start, int length) {
                    composition = comp == null ? "" : comp;
                    printCodepoints("editing", composition);
                }
            });
        }

        Gdx.app.log("Demo", "created. GL version: " + Gdx.graphics.getGLVersion().getVersionString()
                + ", window " + Gdx.graphics.getWidth() + "x" + Gdx.graphics.getHeight()
                + ", density=" + Gdx.graphics.getDensity());
        for (var monitor : Gdx.graphics.getMonitors()) {
            Gdx.app.log("Demo", "monitor: " + monitor.name + " @ " + monitor.virtualX + "," + monitor.virtualY);
        }
    }

    /** 系统中文字体（缺字动态加载），按平台尝试常见字体。 */
    private BitmapFont createChineseFont() {
        String[] candidates = {
                // Windows
                "C:/Windows/Fonts/msyh.ttc", "C:/Windows/Fonts/simhei.ttf", "C:/Windows/Fonts/simsun.ttc",
                // Linux
                "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
                "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
                // macOS
                "/System/Library/Fonts/PingFang.ttc"
        };
        for (String path : candidates) {
            FileHandle file = Gdx.files.absolute(path);
            if (file.exists()) {
                try {
                    var generator = new com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator(file);
                    var param = new com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator.FreeTypeFontParameter();
                    param.size = 22;
                    param.color = new Color(0.92f, 0.95f, 1f, 1f);
                    // freetype 字体缺字按需动态生成，任意中文/emoji(若字体含) 均可渲染
                    param.characters = com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator.DEFAULT_CHARS;
                    BitmapFont f = generator.generateFont(param);
                    generator.dispose();
                    Gdx.app.log("Demo", "Chinese font: " + path);
                    return f;
                } catch (Throwable t) {
                    Gdx.app.log("Demo", "Font failed " + path + ": " + t);
                }
            }
        }
        // 没有系统字体时退回默认字体（无中文能力，但事件测试不受影响）
        Gdx.app.log("Demo", "No CJK system font found, fallback to default font");
        return new BitmapFont();
    }

    @Override
    public void resize(int width, int height) {
        shapeCamera.setToOrtho(true, width, height);
        shapeCamera.update();
        fontCamera.setToOrtho(false, width, height);
        fontCamera.update();
        Gdx.gl20.glViewport(0, 0, width, height);
        if (guiPanel != null) guiPanel.resize(width, height);
        Gdx.app.log("Demo", "resized to " + width + "x" + height);
    }

    @Override
    public void render() {
        elapsed += Gdx.graphics.getDeltaTime();
        frameCount++;

        GL20 gl = Gdx.gl20;
        gl.glClearColor(0.09f, 0.10f, 0.12f, 1f);
        gl.glClear(GL20.GL_COLOR_BUFFER_BIT);

        float cx = Gdx.graphics.getWidth() * 0.62f; // 避开左侧 GUI 面板
        float cy = Gdx.graphics.getHeight() / 2f + 30;
        float r = Math.min(Gdx.graphics.getWidth(), Gdx.graphics.getHeight()) * 0.3f;
        float angle = elapsed * 1.2f;

        shapes.setProjectionMatrix(shapeCamera.combined);
        shapes.begin(ShapeRenderer.ShapeType.Filled);
        float h = (elapsed * 0.1f) % 1f;
        shapes.setColor(hsv(h, 0.75f, 1f));
        shapes.triangle(
                cx + (float) Math.cos(angle) * r, cy + (float) Math.sin(angle) * r,
                cx + (float) Math.cos(angle + 2.0944f) * r, cy + (float) Math.sin(angle + 2.0944f) * r,
                cx + (float) Math.cos(angle + 4.1888f) * r, cy + (float) Math.sin(angle + 4.1888f) * r);
        shapes.end();

        // 文本层（y-up 相机；GUI 面板占顶部左侧，文本行放底部避开）
        int w = Gdx.graphics.getWidth();
        int hh = Gdx.graphics.getHeight();
        batch.setProjectionMatrix(fontCamera.combined);
        batch.begin();
        font.setColor(0.92f, 0.95f, 1f, 1f);
        font.draw(batch, "committed: " + committed, 16, 52);
        Color old = font.getColor();
        font.setColor(1f, 0.8f, 0.3f, 1f);
        font.draw(batch, "composing: " + composition + "_", 16, 28);
        font.setColor(old);
        font.draw(batch, "fps=" + Gdx.graphics.getFramesPerSecond()
                + "  [N]ew window  [C]ontinuous  [F11] fullscreen  [ESC] quit", 16, 76);
        batch.end();

        // scene2d GUI 面板
        guiPanel.update(Gdx.graphics.getDeltaTime());
        guiPanel.draw();

        if (TEST_FULLSCREEN) {
            // 模拟用户连按 F11：全屏↔窗口来回切，复现 native crash
            switch (frameCount) {
                case 90 -> { Gdx.app.log("FSTest", "enter#1 begin"); Gdx.graphics.setFullscreenMode(Gdx.graphics.getDisplayMode()); Gdx.app.log("FSTest", "enter#1 ok"); }
                case 210 -> { Gdx.app.log("FSTest", "leave#1 begin"); Gdx.graphics.setWindowedMode(800, 600); Gdx.app.log("FSTest", "leave#1 ok"); }
                case 330 -> { Gdx.app.log("FSTest", "enter#2 begin"); Gdx.graphics.setFullscreenMode(Gdx.graphics.getDisplayMode()); Gdx.app.log("FSTest", "enter#2 ok"); }
                case 450 -> { Gdx.app.log("FSTest", "leave#2 begin"); Gdx.graphics.setWindowedMode(800, 600); Gdx.app.log("FSTest", "leave#2 ok"); }
                case 570 -> { Gdx.app.log("FSTest", "enter#3 begin"); Gdx.graphics.setFullscreenMode(Gdx.graphics.getDisplayMode()); Gdx.app.log("FSTest", "enter#3 ok"); }
                case 690 -> {
                    Gdx.app.log("FSTest", "leave#3 begin");
                    Gdx.graphics.setWindowedMode(800, 600);
                    Gdx.app.log("FSTest", "fullscreen cycle done without crash");
                }
                default -> {
                }
            }
        }
        if (TEST_MULTI_WINDOW) {
            switch (frameCount) {
                case 90 -> {
                    var config = new cn.pingyuanren.gdx.backends.sdl3.SDL3WindowConfiguration();
                    config.setTitle("auto window");
                    config.setWindowedMode(320, 240);
                    ((SDL3Application) Gdx.app).newWindow(new SecondWindowDemo(), config);
                    Gdx.app.log("MWTest", "second window created");
                }
                case 330 -> {
                    Gdx.app.postRunnable(() -> {
                        var windows = ((SDL3Application) Gdx.app).getWindows();
                        for (int i = windows.size - 1; i > 0; i--) {
                            windows.get(i).closeWindow();
                        }
                    });
                    Gdx.app.log("MWTest", "close requested for extra windows");
                }
                case 500 -> Gdx.app.log("MWTest", "main window still rendering after close");
                default -> {
                }
            }
        }
        if (TEST_LIFECYCLE) {
            switch (frameCount) {
                case 90 -> {
                    Gdx.app.log("LifeTest", "iconify window -> expect pause");
                    ((SDL3Application) Gdx.app).getWindows().first().iconifyWindow();
                }
                case 300 -> {
                    Gdx.app.log("LifeTest", "restore window -> expect resume");
                    ((SDL3Application) Gdx.app).getWindows().first().restoreWindow();
                }
                case 480 -> Gdx.app.log("LifeTest", "still rendering after restore");
                default -> {
                }
            }
        }
        if (frameCount % 120 == 0) {
            Gdx.app.log("Demo", "fps=" + Gdx.graphics.getFramesPerSecond()
                    + " frameId=" + Gdx.graphics.getFrameId());
        }
        if (AUTO_EXIT_SECONDS > 0
                && (System.currentTimeMillis() - createdAt) / 1000.0 >= AUTO_EXIT_SECONDS) {
            Gdx.app.log("Demo", "auto exit after " + AUTO_EXIT_SECONDS + "s, frames=" + frameCount);
            Gdx.app.exit();
        }
    }

    @Override
    public void pause() {
        Gdx.app.log("LifeTest", "listener.pause()");
    }

    @Override
    public void resume() {
        Gdx.app.log("LifeTest", "listener.resume()");
    }

    @Override
    public void dispose() {
        shapes.dispose();
        batch.dispose();
        font.dispose();
        guiPanel.dispose();
        Gdx.app.log("Demo", "disposed. total frames=" + frameCount);
    }

    /** 控制台打印带码点（防 Windows 控制台中文乱码影响判断）。 */
    private static void printCodepoints(String tag, String text) {
        if (text == null || text.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        text.codePoints().forEach(cp -> sb.append(String.format("U+%04X ", cp)));
        System.out.println("[IME] " + tag + ": \"" + text + "\" [" + sb.toString().trim() + "]");
    }

    private static Color hsv(float h, float s, float v) {
        int r, g, b;
        int i = (int) (h * 6);
        float f = h * 6 - i;
        float p = v * (1 - s);
        float q = v * (1 - f * s);
        float t = v * (1 - (1 - f) * s);
        switch (i % 6) {
            case 0 -> { r = 255; g = (int) (t * 255); b = (int) (p * 255); }
            case 1 -> { r = (int) (q * 255); g = 255; b = (int) (p * 255); }
            case 2 -> { r = (int) (p * 255); g = 255; b = (int) (t * 255); }
            case 3 -> { r = (int) (p * 255); g = (int) (q * 255); b = 255; }
            case 4 -> { r = (int) (t * 255); g = (int) (p * 255); b = 255; }
            default -> { r = 255; g = (int) (p * 255); b = (int) (q * 255); }
        }
        return new Color(r / 255f, g / 255f, b / 255f, 1f);
    }

    // ------------------------------------------------------------------
    // 输入事件打印
    // ------------------------------------------------------------------

    @Override
    public boolean keyDown(int keycode) {
        System.out.println("[key] down: " + Input.Keys.toString(keycode) + " (" + keycode + ")");
        if (keycode == Input.Keys.ESCAPE) {
            Gdx.app.exit();
            return true;
        }
        if (keycode == Input.Keys.F11) {
            if (Gdx.graphics.isFullscreen()) {
                Gdx.graphics.setWindowedMode(800, 600);
            } else {
                var mode = Gdx.graphics.getDisplayMode();
                Gdx.graphics.setFullscreenMode(mode);
            }
            return true;
        }
        if (keycode == Input.Keys.N) {
            // 多窗口测试：开第二个窗口（WindowListener 回调打印到控制台）
            var config = new cn.pingyuanren.gdx.backends.sdl3.SDL3WindowConfiguration();
            config.setTitle("second window");
            config.setWindowedMode(400, 300);
            config.setWindowListener(new cn.pingyuanren.gdx.backends.sdl3.SDL3WindowListener() {
                @Override
                public void created(SDL3Window window) {
                    System.out.println("[win2] created id=" + window.getWindowID());
                }

                @Override
                public void iconified(boolean isIconified) {
                    System.out.println("[win2] iconified=" + isIconified);
                }

                @Override
                public void maximized(boolean isMaximized) {
                    System.out.println("[win2] maximized=" + isMaximized);
                }

                @Override
                public void focusLost() {
                    System.out.println("[win2] focus lost");
                }

                @Override
                public void focusGained() {
                    System.out.println("[win2] focus gained");
                }

                @Override
                public boolean closeRequested() {
                    System.out.println("[win2] close requested");
                    return true;
                }

                @Override
                public void filesDropped(String[] files) {
                    System.out.println("[win2] files dropped: " + java.util.Arrays.toString(files));
                }

                @Override
                public void refreshRequested() {
                    System.out.println("[win2] refresh requested");
                }
            });
            ((SDL3Application) Gdx.app).newWindow(new SecondWindowDemo(), config);
            return true;
        }
        if (keycode == Input.Keys.B) {
            // 无边框窗口切换（无标题栏窗口化形态）
            decorated = !decorated;
            Gdx.graphics.setUndecorated(!decorated);
            Gdx.app.log("Demo", "decorated = " + decorated);
            return true;
        }
        if (keycode == Input.Keys.G) {
            // 游戏式全屏（borderless fullscreen）：瞬时切换、不改显示模式
            gameFullscreen = !gameFullscreen;
            ((cn.pingyuanren.gdx.backends.sdl3.SDL3Graphics) Gdx.graphics)
                    .setFullscreenDesktop(gameFullscreen);
            Gdx.app.log("Demo", "borderless fullscreen = " + gameFullscreen);
            return true;
        }
        if (keycode == Input.Keys.O) {
            // SDL3 原生文件对话框测试（异步回调转同步阻塞）
            Gdx.app.postRunnable(() -> {
                Gdx.app.log("Dialog", "open dialog...");
                String path = cn.pingyuanren.gdx.backends.sdl3.Sdl3FileDialog.openFile(
                        ((SDL3Application) Gdx.app).getWindows().first().getWindowHandle(), "png", "jar");
                Gdx.app.log("Dialog", "openFile -> " + path);
            });
            return true;
        }
        if (keycode == Input.Keys.H) {
            // 光标可见性测试（SDL3 真 API：SDL_HideCursor/SDL_ShowCursor/SDL_CursorVisible）
            boolean visible = cn.pingyuanren.gdx.backends.sdl3.SDL3Cursor.isCursorVisible();
            if (visible) {
                cn.pingyuanren.gdx.backends.sdl3.SDL3Cursor.hideCursor();
            } else {
                cn.pingyuanren.gdx.backends.sdl3.SDL3Cursor.showCursor();
            }
            Gdx.app.log("Demo", "cursor visible: " + !visible);
            return true;
        }
        if (keycode == Input.Keys.C) {
            // 非连续渲染测试：切换后空闲时低帧率，事件触发重绘
            boolean continuous = !Gdx.graphics.isContinuousRendering();
            Gdx.graphics.setContinuousRendering(continuous);
            Gdx.app.log("Demo", "continuous rendering = " + continuous);
            return true;
        }
        return false;
    }

    @Override
    public boolean keyUp(int keycode) {
        System.out.println("[key] up  : " + Input.Keys.toString(keycode));
        return false;
    }

    @Override
    public boolean keyTyped(char character) {
        System.out.println("[text] keyTyped: '" + character + "' (0x" + Integer.toHexString(character) + ")");
        return false;
    }

    @Override
    public boolean touchDown(int screenX, int screenY, int pointer, int button) {
        System.out.println("[mouse] down: " + button + " @ " + screenX + "," + screenY);
        return false;
    }

    @Override
    public boolean touchUp(int screenX, int screenY, int pointer, int button) {
        System.out.println("[mouse] up  : " + button + " @ " + screenX + "," + screenY);
        return false;
    }

    @Override
    public boolean touchCancelled(int screenX, int screenY, int pointer, int button) {
        System.out.println("[mouse] cancelled: " + button + " @ " + screenX + "," + screenY);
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
        System.out.println("[wheel] " + amountX + ", " + amountY);
        return false;
    }
}
