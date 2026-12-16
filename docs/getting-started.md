# gdx-backend 上手指南（sdl3 后端）

**[English](./getting-started-en.md)** | 中文

这份从零开始：怎么引、第一个窗口、配置项、输入法、多窗口、文件对话框、两套音频、native-image 打包、和官方后端的差异、排错。
只想要个概览的看 [README](../README.md)；每个版本为什么这么改看 [implementation-notes.md](./implementation-notes.md)。

- [0. 一分钟版](#0-一分钟版)
- [1. 准备](#1-准备)
- [2. 第一个窗口](#2-第一个窗口)
- [3. 配置项](#3-配置项)
- [4. 输入法（IME）](#4-输入法ime)
- [5. 多窗口](#5-多窗口)
- [6. 文件对话框与拖放](#6-文件对话框与拖放)
- [7. 非连续渲染、拖边框时实时出帧](#7-非连续渲染拖边框时实时出帧)
- [8. 音频：OpenAL 还是 SDL3](#8-音频openal-还是-sdl3)
- [9. 从官方 lwjgl3 后端换过来](#9-从官方-lwjgl3-后端换过来)
- [10. GraalVM native-image](#10-graalvm-native-image)
- [11. 和官方后端的差异、已知问题](#11-和官方后端的差异已知问题)
- [12. 排错](#12-排错)
- [13. 自己构建、跑自检](#13-自己构建跑自检)

---

## 0. 一分钟版

```java
SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
config.setTitle("Hello SDL3");
config.setWindowedMode(960, 600);
new SDL3Application(new MyApplicationListener(), config);
```

`new SDL3Application(...)` 阻塞到窗口关掉。`ApplicationListener`、`Gdx.*`、Scene2D 全部和用官方 lwjgl3 后端时一样。

## 1. 准备

- **JDK 25 或更新**。`sdl3` 的字节码是按 25 出的，LWJGL 3.4 调原生库走的 FFM 也要新 JDK。
- 一个普通的 Gradle 工程。最小的一份 `build.gradle`：

```groovy
plugins {
    id 'application'
}

repositories {
    mavenCentral()      // 首发以后从这儿拿
    mavenLocal()        // 首发之前：先在本仓库跑 ./gradlew :sdl3:publishToMavenLocal
}

dependencies {
    implementation 'cn.pingyuanren:sdl3:0.2.13'       // 版本号以 Central 上的最新版为准
    implementation 'com.badlogicgames.gdx:gdx:1.14.2'

    // 要用 FreeType 字体的话（sdl3 自己不需要）
    implementation 'com.badlogicgames.gdx:gdx-freetype:1.14.2'
    implementation 'com.badlogicgames.gdx:gdx-freetype-platform:1.14.2:natives-desktop'

    // ⚠️ 不要再引 com.badlogicgames.gdx:gdx-backend-lwjgl3，也别引别的会把它带进来的包——会撞类
}

application {
    mainClass = 'com.example.hello.Hello'
}

run {
    // LWJGL 3.4 用 FFM 调原生库；不带的话 JDK 25 每次启动都警告，以后的 JDK 会直接拦
    jvmArgs '--enable-native-access=ALL-UNNAMED'
}
```

> Windows / Linux / macOS（x64、arm64）的 LWJGL natives 和 libGDX 的 natives 已经作为 `runtime` 依赖带在 `sdl3` 里了，不用再自己加
> `gdx-platform:natives-desktop`、`lwjgl::natives-windows` 那一串（上面 FreeType 的那条是它自己的）。

## 2. 第一个窗口

```java
package com.example.hello;

import cn.pingyuanren.gdx.backends.sdl3.SDL3Application;
import cn.pingyuanren.gdx.backends.sdl3.SDL3ApplicationConfiguration;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;

public class Hello {
    public static void main(String[] args) {
        SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
        config.setTitle("Hello SDL3");
        config.setWindowedMode(960, 600);
        config.setVSyncEnabled(true);
        config.setInitialBackgroundColor(new com.badlogic.gdx.graphics.Color(0.09f, 0.10f, 0.12f, 1f));

        new SDL3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                Gdx.app.log("Hello", "GL " + Gdx.graphics.getGLVersion().getVersionString()
                        + ", window " + Gdx.graphics.getWidth() + "x" + Gdx.graphics.getHeight());
            }

            @Override
            public void render() {
                Gdx.gl20.glClearColor(0.09f, 0.10f, 0.12f, 1f);
                Gdx.gl20.glClear(GL20.GL_COLOR_BUFFER_BIT);
            }
        }, config);
    }
}
```

窗口是 SDL 建的，上下文是 OpenGL 的：`Gdx.gl20` 是 `GL20`（缺省）。要 core profile 的 GL30 / 31 / 32：

```java
config.useGL(SDL3ApplicationConfiguration.GLEmulation.GL32);
config.setGL30ContextVersion(3, 2);      // GL30+ 的主 / 次版本，缺省 3.2
```

## 3. 配置项

`SDL3ApplicationConfiguration` 继承 `SDL3WindowConfiguration`（主窗口的窗口级配置），再往上加应用级的。名字、含义都对齐官方的
`Lwjgl3ApplicationConfiguration`，下面只列常用的；全部的看源码里的 Javadoc。

### 3.1 窗口级（`SDL3WindowConfiguration`，第二个窗口也用这一份）

| 方法 | 缺省 | 说明 |
|------|------|------|
| `setTitle(String)` | `""` | 窗口标题 |
| `setWindowedMode(int w, int h)` | 640×480 | 窗口模式下的尺寸（逻辑坐标） |
| `setWindowPosition(int x, int y)` | 系统定 | 初始位置（跨显示器的虚拟桌面坐标） |
| `setResizable(boolean)` | `true` | 能不能拖边框改大小 |
| `setDecorated(boolean)` | `true` | 有没有标题栏和边框 |
| `setMaximized(boolean)` | `false` | 启动时就最大化 |
| `setSizeLimits(int minW, int minH, int maxW, int maxH)` | 不限 | 最小 / 最大尺寸，-1 表示不限 |
| `setInitialVisible(boolean)` | `true` | 创建时窗口是否可见（无头自检就靠它） |
| `setFullscreenMode(SDL3Graphics.SDL3DisplayMode)` | — | 启动即按某个显示器模式全屏 |
| `setFullscreenDesktop(boolean)` | `false` | 启动即"桌面全屏"（不改显示模式） |
| `setWindowIcon(FileType, String... filePaths)` | — | 窗口图标；RGBA8888 的 Pixmap 或 PNG 最稳，macOS 上无效 |
| `setWindowListener(SDL3WindowListener)` | — | 窗口事件回调（见第 5 节） |
| `setInitialBackgroundColor(Color)` | 黑 | 窗口创建后头两帧的清屏色 |
| `setVSyncEnabled(boolean)` | `true` | 垂直同步 |
| `setAutoIconify(boolean)` | `true` | 全屏窗口失焦时自动最小化（对齐 GLFW 的 `GLFW_AUTO_ICONIFY`） |
| `useHdpiMode(HdpiMode)` | `Logical` | 高分屏下坐标按逻辑像素还是物理像素 |

### 3.2 应用级（`SDL3ApplicationConfiguration`）

| 方法 | 缺省 | 说明 |
|------|------|------|
| `useGL(GLEmulation)` | `GL20` | `GL20` / `GL30` / `GL31` / `GL32`；GL30 起是 core profile |
| `setGL30ContextVersion(int, int)` | 3.2 | GL30+ 的主 / 次版本 |
| `setFramebufferConfig(r, g, b, a, depth, stencil, samples)` | 8888 / 16 / 0 / 0 | 帧缓冲位深、深度、模板、MSAA |
| `setTransparentFramebuffer(boolean)` | `false` | 透明帧缓冲 |
| `setForegroundFPS(int)` | 0（不限） | 前台目标帧率；垂直同步优先 |
| `setIdleFPS(int)` | 60 | 非连续渲染下空闲时的帧率 |
| `setPauseWhenMinimized(boolean)` | `true` | 最小化时 `pause()` |
| `setPauseWhenLostFocus(boolean)` | `false` | 失焦时 `pause()` |
| `disableAudio(boolean)` | `false` | 完全不开音频 |
| `setAudioApi(AudioApi)` | `OPENAL` | 声音走哪条路（见第 8 节） |
| `setAudioConfig(int sources, int bufferSize, int bufferCount)` | 16 / 512 / 9 | OpenAL 那条路的设备参数 |
| `setImeImplementedUi(ImeImplementedUi)` | `OS` | 输入法的界面由谁画（见第 4 节） |
| `setLiveResizeRendering(boolean)` | `false` | 拖边框时实时出帧（见第 7 节） |
| `setPreferencesConfig(String dir, FileType)` | `.prefs/` / External | `Gdx.app.getPreferences()` 存哪儿 |
| `enableGLDebugging(PrintStream)` | 关 | 把驱动的 GL 调试消息打到这个流（需要 GL43 / KHR_debug） |

> `setImeImplementedUi` 必须在 SDL 初始化以前定，所以只能写在配置里：后端在自己的构造函数里设，应用启动以后改不了。

### 3.3 系统属性（启动参数，优先于配置）

| 属性 | 取值 | 说明 |
|------|------|------|
| `-Dsdl3.liveResize=` | `true` / `false` | 拖边框时实时出帧；盖过 `setLiveResizeRendering` |
| `-Dsdl3.audio=` | `sdl` / `openal` | 声音走哪条路；盖过 `setAudioApi`。写错了按配置，并在日志里说一声 |

### 3.4 运行中改窗口

这些不在 libGDX 的 `Graphics` 接口里，要先转成 `SDL3Graphics`（或者从它拿到 `SDL3Window`）：

```java
SDL3Graphics g = (SDL3Graphics) Gdx.graphics;

g.setAlwaysOnTop(true);            // 置顶；isAlwaysOnTop()
g.setUndecorated(false);           // 运行中去掉 / 加回标题栏和边框
g.setFullscreenDesktop(true);      // 桌面全屏（不改显示模式，切得快）
int theme = g.getSystemTheme();    // 系统外观：0 认不出来，1 浅色，2 深色

SDL3Window window = g.getWindow();
long handle = window.getWindowHandle();    // 给 Sdl3FileDialog 用
window.closeWindow();                       // 关掉自己
```

系统切了深浅色 SDL 会发事件，但这个后端没往外转：要跟着变的应用隔一阵问一次 `getSystemTheme()`。

## 4. 输入法（IME）

缺省（`ImeImplementedUi.OS`）和官方 GLFW 后端的观感一样：组字中的文本、候选窗全由系统 / 输入法自己画，应用只收到上屏以后的字
（`keyTyped`）。Windows 上 SDL 在这种模式下不处理组合消息，一条组字事件都不发。

想自己画"打拼音时组到一半的那段文本"（比如画在光标处）：配置里选 `COMPOSITION`，再挂一个接收的：

```java
// 启动前（配置里）
config.setImeImplementedUi(SDL3ApplicationConfiguration.ImeImplementedUi.COMPOSITION);

// 启动后
if (Gdx.input instanceof SDL3Input sdl3Input) {
    // 候选窗跟着输入位置走（y 向下的逻辑坐标）
    sdl3Input.setTextInputRectangle(caretX, caretY, width, lineHeight);

    sdl3Input.setTextInputDelegate(new SDL3Input.Sdl3TextInputDelegate() {
        @Override
        public void onTextEditing(String composition, int start, int length) {
            preedit = composition == null ? "" : composition;   // 组字中的文本；start / length 是光标和选区，-1 表示整段
        }
        // onTextInput 不用管：上屏的字同时会从 keyTyped 进输入处理器，照常处理就行
    });
}
```

- 光标挪了就再调一次 `setTextInputRectangle`。
- **候选窗由应用画**（`"composition,candidates"`，独占全屏、系统界面看不见的时候用）还没接出来：后端没把 SDL 的候选事件往上抛。

文字输入一直是开着的（SDL 的 TEXT_INPUT 事件）。`Gdx.input.getTextInput()` 那种"弹一个输入框"这个后端没有：它按 libGDX 的约定在渲染线程上回调
"取消了"，第一次调会在日志里说一声。要单行输入框的应用自己画（Scene2D 的 TextField 就行）。

## 5. 多窗口

```java
SDL3Application app = (SDL3Application) Gdx.app;

SDL3WindowConfiguration config2 = new SDL3WindowConfiguration();
config2.setTitle("second");
config2.setWindowedMode(400, 300);
config2.setWindowListener(new SDL3WindowListener() {
    @Override public void created(SDL3Window window) { }
    @Override public void iconified(boolean isIconified) { }
    @Override public void maximized(boolean isMaximized) { }
    @Override public void focusLost() { }
    @Override public void focusGained() { }
    @Override public boolean closeRequested() { return true; }    // 返回 false = 不让用户关
    @Override public void filesDropped(String[] files) { }        // 拖文件进这个窗口
    @Override public void refreshRequested() { }
});

SDL3Window window2 = app.newWindow(anotherApplicationListener, config2);
```

- 每个窗口有自己的 `Graphics` / `Input` / 监听器；GL 上下文共享（贴图可以跨窗口用）。
- 某个窗口的回调在执行时，`Gdx.graphics` / `Gdx.input` / `Gdx.app` 这些静态变量指向的就是这个窗口（后端在切上下文时一并切）。
- `app.getWindows()` 是所有窗口（第一个是主窗口）。**最后一个**窗口关掉，应用退出；主窗口关了、别的窗口还开着的话，应用不退。
- 主窗口的 `SDL3WindowListener` 八个方法都要实现（接口没有缺省实现）；用不上的留空。

## 6. 文件对话框与拖放

SDL 3.2 起有原生的文件对话框，这个后端把它包成了同步的：

```java
long handle = ((SDL3Graphics) Gdx.graphics).getWindow().getWindowHandle();

String open = Sdl3FileDialog.openFile(handle, "png", "jpg");                     // 单选；取消是 null
List<String> many = Sdl3FileDialog.openFiles(handle, true,
        new Sdl3FileDialog.Filter("图片", "*.png"));                             // 可多选
String save = Sdl3FileDialog.saveFile(handle, "未命名.md",
        new Sdl3FileDialog.Filter("Markdown", "*.md"));                          // 带默认文件名
String dir = Sdl3FileDialog.pickFolder(handle);                                  // 选目录
```

- 在**渲染线程**上调（比如 `render()` 里、或者 `Gdx.app.postRunnable(...)` 里）：对话框开着的时候主循环在泵消息。
- `Filter` 是 `record Filter(String name, String pattern)`。SDL 3.4 对 pattern 查得严：只认 `[a-zA-Z0-9_.-]` 和一个单独的 `*`，
  **不支持 `*.png;*.jpg` 这种写法**——多种扩展名传多个 `Filter`。
- 不用再引 lwjgl-nfd。

拖放走窗口回调，不用自己写钩子：

```java
config.setWindowListener(new SDL3WindowListener() {
    // ……其余七个方法
    @Override
    public void filesDropped(String[] files) {
        for (String path : files) open(path);       // 一次拖进来的几个文件一起到
    }
});
```

拖放源给的是"文本"、内容又正好是一个存在的本地文件的绝对路径时（IDEA 的项目树这类两种格式都给的来源），也当文件处理。

## 7. 非连续渲染、拖边框时实时出帧

**非连续渲染**（工具类应用省电用）：没有输入的时候不画，要画的时候喊一声。

```java
Gdx.graphics.setContinuousRendering(false);
// ……有东西变了：
Gdx.graphics.requestRendering();      // 下一帧画一次
```

空闲时主循环在 `SDL_WaitEventTimeout` 上等，不空转；空闲帧率由 `setIdleFPS` 管。

**拖边框时实时出帧**：缺省和官方 GLFW 后端一样——拖动改窗口大小时画面冻住，松手立刻刷新。打开以后拖的过程中就跟着走：

```java
config.setLiveResizeRendering(true);          // 或者启动参数 -Dsdl3.liveResize=true（它优先）
```

- 看它开没开：启动日志里有一行 `resize watch 已挂上`；`app.getLiveResizeFrames()` 是它到目前为止出的帧数。
- **应用要守的一条**：开着它时 `resize` / `render` 会在拖动过程中被调，里面**不要改窗口状态**（切全屏、改窗口大小、最大化……）、
  **不要推 SDL 事件**——SDL 派发这些事件的时候拿着一把不可重入的锁，同线程再进一次会死锁。这一帧里应用抛的异常只打日志，不带崩进程。

## 8. 音频：OpenAL 还是 SDL3

```java
SDL3ApplicationConfiguration config = new SDL3ApplicationConfiguration();
config.setAudioApi(AudioApi.SDL);       // 缺省 OPENAL；-Dsdl3.audio=sdl|openal 优先于它
```

| | OpenAL（缺省） | SDL3（0.2.11 起） |
|---|---|---|
| 和官方后端的关系 | 原样搬过来的那一套 | 新写的，在 `cn.pingyuanren.gdx.backends.sdl3.audio` |
| 加载什么 | OpenAL Soft | 不加载 OpenAL；一个 SDL 的逻辑设备，到第一次出声才开 |
| Music 的解码 | 每帧在渲染线程上解一块，主循环卡住（拖窗口）音乐就断 | 每条 Music 自己的线程解了往 SDL 的流里排，主循环卡着也照放 |
| WAV | 8 / 16 位 PCM、32 / 64 位浮点 | PCM 8 / 16 / 24 / 32 位、浮点 32 / 64 位、A-law、mu-law、IMA ADPCM、MS ADPCM、WAVE_FORMAT_EXTENSIBLE |
| mp3 / ogg | JLayer / jorbis | JLayer / stb_vorbis |
| 声音的来源 | 文件 | 文件、字节数组、`ByteBuffer`、流、现成的 PCM（格式按内容认） |
| `AudioDevice.pause()` | 空的 | 真管用 |
| `AudioRecorder` | Java Sound | SDL 的录音设备 |

libGDX 的 `Audio` / `Music` / `Sound` 接口两边一样，老代码不用改。SDL 这边多出来的入口：

```java
SdlAudio audio = (SdlAudio) Gdx.audio;                          // 走 SDL 的时候 Gdx.audio 就是它

Music fromBytes = audio.newMusic(bytes);                        // 字节数组
Music fromStream = audio.newMusic(inputStream);                 // 第一次读到内存里，之后可以循环、定位
Music live = audio.newMusic(new AudioSource() {              // 每次 play 重新取一条（open() 可以抛异常，所以用匿名类写）
    @Override public InputStream open() throws Exception { return socket.getInputStream(); }
    @Override public String name() { return "网络流"; }
});
Sound raw = audio.newSoundFromPcm(shorts, 1, 22050);            // 现成的 PCM

// 个别声音非要走另一条路
Music oldWay = audio.newMusic(bytes, AudioApi.OPENAL);
OpenALLwjgl3Audio openal = (OpenALLwjgl3Audio) ((SDL3Application) Gdx.app).getAudio(AudioApi.OPENAL);   // getAudio 返回的是 Audio，要转一下
```

拿 native-image 打包、又不想带 OpenAL Soft 的话，切到 SDL 这条路就行（它不加载 OpenAL）。

## 9. 从官方 lwjgl3 后端换过来

1. 把 `com.badlogicgames.gdx:gdx-backend-lwjgl3` 换成 `cn.pingyuanren:sdl3`。**两个不能同时引**：这个后端带着官方后端里
   不碰 GLFW 的类（`com.badlogic.gdx.backends.lwjgl3.*`，包名没改），同时引会撞类。
2. `Lwjgl3Application` / `Lwjgl3ApplicationConfiguration` → `SDL3Application` / `SDL3ApplicationConfiguration`。
3. 多窗口：`Lwjgl3Window` / `Lwjgl3WindowConfiguration` / `Lwjgl3WindowListener` → `SDL3Window` / `SDL3WindowConfiguration` / `SDL3WindowListener`。
4. 自己 `import org.lwjgl.glfw.*` 调过 GLFW 的地方得改：GLFW 的功能这里都有对应的（置顶、系统外观、光标显隐……），实在没有的可以用 Java 25 的 FFM 直接调 SDL。

`Gdx.*`、`ApplicationListener`、Scene2D、`gdx-freetype`、资源加载……一行不用动。第 11 节列了行为上不一样的地方。

## 10. GraalVM native-image

这个后端就是冲着"能打成原生可执行文件"弄的：没有 AWT / Swing（不会带进 `awt.dll`、`jawt.dll`）、没有 JNI、没有 `java.desktop`。
但**这个仓库自己不带 native-image 的元数据**——元数据是跟着应用走的。gdx-md 那边的做法，可以照搬：

1. **采集**：带着 tracing agent 把应用完整用一遍，退出时它把反射 / 资源 / JNI 配置写出来：
   `-agentlib:native-image-agent=config-output-dir=<输出目录>`（运行时要带 `--enable-native-access=ALL-UNNAMED`）。
2. **整理**：把采集结果并进工程的 `META-INF/native-image/`（或者用 `-H:ConfigurationFileDirectories=` 指过去），
   去掉只有工具才会走的那些。
3. **补采集不到的原生下调签名**：SDL 的下调只有真走到才会被记下来。下面这些要么是用户不操作就走不到、要么是 native-image 推不出来的，
   gdx-md 的元数据里是手写的（签名照 LWJGL 的 `nSDL_*` 绑定抄）：
   - `SDL_OpenURL`：`(jlong)->jboolean`
   - `SDL_SetWindowAlwaysOnTop`：`(jlong, jboolean)->void`；`SDL_GetSystemTheme`：`()->jint`
   - `SDL_HasClipboardData`：`(jlong)->jboolean`
   - 走 SDL 音频那条路的话还有一串音频设备的下调，名字见 [implementation-notes.md](./implementation-notes.md) 里 0.2.11 那一条
4. **打**：`native-image` 的时候带上 `-H:+ReportExceptionStackTraces`，出来问题好看栈。

采集到的配置别直接全信：自检工具、出图工具自己的反射也在里面。每个版本改了哪些下调，都在 [implementation-notes.md](./implementation-notes.md) 里。

## 11. 和官方后端的差异、已知问题

**平台限制**（改不了）：

- ANGLE（macOS 上走 Metal 的 GLES）不支持；macOS 窗口图标无效（官方也一样）。
- 窗口图标 SDL 只收一个尺寸：`setWindowIcon(...)` 传了多个也取第一个（官方 GLFW 版收多尺寸、由系统挑）。

**行为不一样**：

- `Gdx.input.getTextInput()` 没有"弹一个输入框"：按 libGDX 的约定在渲染线程上回调"取消了"。官方版弹的是 Swing 的对话框——这正是 AWT 进包的来源。
- `Gdx.net.openURI` 走 `SDL_OpenURL`，不走 `java.awt.Desktop`。
- 拖动改窗口大小时缺省冻住画面（和官方一样）；可以打开实时出帧。
- 光标显隐是真的显隐：`SDL3Cursor.hideCursor() / showCursor() / isCursorVisible()`，`SystemCursor.None` 也完整支持。

**已知问题**：

- **切全屏后黑一下**（主屏是 4K 120Hz 时明显；4K 60Hz 或另一台 60Hz 的机器上只是换帧卡四五十毫秒）。是 SDL3 + OpenGL 的已知问题：
  卡的是切完之后第一次换帧，不是后端的调用慢，也不是垂直同步。排查记录见 implementation-notes。
  没有干净的变通：不举 SDL 的全屏旗子、去掉边框自己把窗口铺满显示器的时候量着不卡，但那次量的时候窗口有几秒没焦点，对照不算数
  （`-Dsdl3.fs=desktop` 是为这件事留的二分开关，不是解决办法）。
- 窗口本来就不是全屏的时候调 `setWindowedMode`，会白等"出全屏"事件等满 500 毫秒（那个事件不会来）。没修。
- 候选窗由应用画还没接出来；系统切深浅色不往外发事件。

**对齐了的**（以前这里有差异，现在没有）：GL debug（`enableGLDebugging`）、GL30+ 的 FORWARD_COMPATIBLE、`HdpiUtils.glViewport` 那个 resize、
F1–F24 / 锁键 / 小键盘边角键的映射、`autoIconify`、鼠标键的编号（0.2.2 起换算对了）。

## 12. 排错

| 现象 | 多半是 |
|------|--------|
| `UnsupportedClassVersionError` | JDK 不到 25。`java -version` 看一眼，Gradle 用的 JDK 也要 25+ |
| 启动就崩，日志里有 `Failed to load library` / 找不到 natives | natives 被排掉了（`lwjgl`、`lwjgl-sdl`、`lwjgl-opengl`、`lwjgl-openal`、`lwjgl-stb` 和 `gdx` 的 natives 一个都不能少） |
| 类冲突、`LinkageError`、行为莫名其妙 | 同时引了官方 `gdx-backend-lwjgl3`（或者依赖它的包）。去掉 |
| 启动打一大串 `WARNING: A restricted method in java.lang.System has been called` | 没带 `--enable-native-access=ALL-UNNAMED` |
| 打中文看不到"组字中"的文本 | 缺省就是这样的（和 GLFW 版一样）。要自己画：配置里选 `COMPOSITION`，见第 4 节 |
| 候选窗离光标很远 | `setTextInputRectangle` 没调，或者光标挪了没跟着改 |
| 右键菜单不出现 | 0.2.2 以前鼠标键编号是错的（右键成了中键）。升级 |
| 复制一篇长文章报 `OutOfMemoryError: Out of stack space` | 0.2.10 以前的问题。升级 |
| 拖窗口的时候界面不刷新 | 打开 `setLiveResizeRendering(true)` |
| 拖窗口的时候音乐断 | OpenAL 那条路的老毛病。切 `AudioApi.SDL` |
| 进全屏黑一下 | 第 11 节的已知问题 |
| 启动日志里有一行 `sdl3.audio=... 不认识` | `-Dsdl3.audio` 写错了，只认 `sdl` / `openal` |

## 13. 自己构建、跑自检

```bash
./gradlew build                                # 全模块构建
./gradlew :demo:run                            # 交互 demo（ESC 退出，F11 全屏，N 开第二窗口，C 切非连续渲染）
./gradlew :demo:run -Dsdl3.autoExitSeconds=5   # 不操作、5 秒自动退出的冒烟（窗口还是会出来）
```

无头自检（窗口隐藏、不出声；`-PmainClass=` 换成自检类）：

```bash
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.LiveResizeSelfCheck   # 实时出帧，53 项，只在 Windows 上
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.MouseButtonSelfCheck  # 鼠标键映射，17 项
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.DesktopFreeSelfCheck  # openURI / getTextInput，13 项
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.ImeSelfCheck          # 输入法配置到了 SDL 手里
./gradlew :demo:run -PmainClass=cn.pingyuanren.gdx.backend.demo.AudioSelfCheck         # 音频，132 项（SDL 的 dummy 驱动）
./gradlew :sdl3:noDesktopCheck                # class 里不许有 AWT / Swing
```

发到本地仓库、发到 Maven Central 见 [publish-maven-central.md](./publish-maven-central.md)。
