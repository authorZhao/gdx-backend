# 🎮 gdx-backend

**[English](./README.en.md)** | 中文

> **libGDX 的桌面后端集合** —— 窗口、输入、输入法这些平台层交给 SDL3，渲染照走 OpenGL。

- 🏠 项目主页：<https://www.pingyuanren.cn>
- 💻 GitHub：<https://github.com/authorZhao/gdx-backend>
- 📦 Maven Central：`cn.pingyuanren:sdl3`（namespace 对应域名 `pingyuanren.cn`；**首发还没发**，在这之前用 mavenLocal，见下面「引入」）
- 🔓 完全开源（MPL 2.0，允许商用）

---

## 🤔 这是什么

`gdx-backend` 是给 **libGDX** 做的桌面后端。现在有一个模块 `sdl3`：用 **SDL3** 接管桌面窗口、事件循环、键鼠和输入法，
渲染继续走 LWJGL 的 OpenGL 绑定。类名、配置项、回调签名都对齐官方的 `gdx-backend-lwjgl3`，一个现成的 libGDX 桌面工程，
把启动类换掉就能跑在这个后端上。

为什么要换掉 GLFW：

- **输入法** 🈶：GLFW 后端的 CJK 输入是短板。SDL3 原生提供组合输入事件（打拼音时"组字中的那段文本"），
  应用可以自己把它画在光标处，候选窗还能跟着光标走。
- **窗口事件齐全** 🪟：多窗口、拖文件进窗口、关窗口前拦一下、置顶、系统深浅色……都是原生事件，不用绕。
- **不带 AWT / Swing** 🚫：官方后端有两处用到 `java.awt` / `javax.swing`，用 GraalVM `native-image` 打包时会带进
  `awt.dll`、`jawt.dll` 和一串 `java.desktop` 的类。这个后端一处都没有，`./gradlew :sdl3:noDesktopCheck` 盯着。
- **音频多一个选择** 🔊：除了官方那套 OpenAL，还能切到 SDL3 自己的音频设备（不开 OpenAL，解码不占渲染线程）。

它和 [bs-ui](https://github.com/authorZhao/bs-ui) 是平级的两个仓库、互不依赖：bs-ui 管"界面长什么样"（Scene2D 组件），
`gdx-backend` 管"窗口、输入、声音这些平台层"。两个一起用，就是一个纯 libGDX 的桌面应用；只用其中一个也行。

## 📊 当前状态

**能用，但还在 0.x。** ✅

`sdl3` 已经在一个真实的桌面应用里天天跑（gdx-md，见下面「效果展示」）：多窗口、输入法、GL 协商、非连续渲染、
文件对话框、拖放、两套音频都在用。仓库里带了一组无头自检（窗口隐藏、不出声），对着 SDL 的队列和 dummy 驱动把关键路径过一遍。

还没到的：Linux / macOS 没有系统验证过；切全屏在个别高刷新率的屏上会黑一下（SDL3 + OpenGL 的已知问题，见下面「与官方后端的差异」）。

## ✨ 特性

### 🪟 窗口与事件

- **多窗口**：`newWindow(listener, config)`，每个窗口有自己的 Graphics / Input，GL 上下文共享，事件按窗口号分发
- **窗口回调全集**：创建、最小化、最大化、得到 / 失去焦点、请求关闭（可以拦下）、拖放文件、刷新请求
- **窗口属性全集**：图标、位置、最小 / 最大尺寸、最大化 / 最小化 / 还原、焦点、显隐、透明帧缓冲、全屏、标题、垂直同步、置顶、无边框
- **拖边框时实时出帧**（可选）：官方 GLFW 后端拖动改窗口大小时画面是冻住的，松手才刷新；打开 `setLiveResizeRendering(true)` 后拖的过程中就跟着走
- **非连续渲染**：`setContinuousRendering(false)` + `requestRendering()`，空闲时在 `SDL_WaitEventTimeout` 上等，不空转
- **生命周期**：最小化时暂停、失焦时暂停（可选）、空闲帧率、前台帧率

### ⌨️ 输入与输入法

- **输入层是官方语义**：事件队列分发、按键重复、`isKeyPressed(ANY_KEY)`、justPressed、HIDPI 坐标缩放、catchKey，都对齐官方后端
- **输入法** 🈶：`ImeImplementedUi.COMPOSITION` 下 SDL 会把"组字中的文本"发给应用（`setTextInputDelegate`），候选窗还是系统的；
  `setTextInputRectangle` 让候选窗跟着输入位置走
- **原生文件对话框**：`Sdl3FileDialog`（打开 / 保存 / 选目录），不用再引 lwjgl-nfd
- **拖放文件**：`SDL3WindowListener.filesDropped(String[])`，一次拖进来的几个文件一起给
- **光标**：`SDL3Cursor.hideCursor() / showCursor() / isCursorVisible()`

### 🔊 音频：两套，自己选

- **OpenAL（缺省）**：从官方后端原样搬过来的那一套，老代码不用改一行
- **SDL3 音频**（0.2.11 起）：`config.setAudioApi(AudioApi.SDL)`。不开 OpenAL Soft；每条 Music 在自己的线程里解码，主循环卡住（拖窗口）音乐不断；
  WAV 认的编码多了；声音的来源不一定是文件（字节数组、流、现成的 PCM），格式按内容认（wav / mp3 / ogg）

### 🧱 工程上

- **不依赖 AWT / Swing**：`noDesktopCheck` 扫编译出来的 class，有就直接失败；发到 mavenLocal 和 Maven Central 之前都自动跑
- **不依赖官方后端 jar**：官方 `gdx-backend-lwjgl3` 里不碰 GLFW 的类（GL 转发、Files / Net / Preferences、OpenAL 音频栈）已经源码级拷进来，
  文件头标着 `COPIED VERBATIM`，保留 Apache 2.0 版权头（明细见 [NOTICE](./NOTICE)）
- **GraalVM native-image 友好**：没有 AWT、没有 JNI、下调签名都有记录；gdx-md 的原生可执行文件就是用它打的
- **无头自检**：实时出帧 53 项、鼠标键映射 17 项、openURI / 文字输入框 13 项、输入法配置、音频 132 / 151 项（dummy / disk 驱动，不出声）

## ☕ 环境要求

| 项目 | 要求 |
|------|------|
| ☕ **Java** | **JDK 25+**（构建和运行都是：字节码按 25 出，LWJGL 3.4 走的 FFM 也要新 JDK） |
| 🎮 libGDX | 1.14.2 |
| 🪟 LWJGL | 3.4.3（官方自带的 SDL 3.4.14 绑定 `org.lwjgl:lwjgl-sdl`） |
| 🧱 构建工具 | Gradle（仓库自带 wrapper，无需安装） |

> ℹ️ 跑 JVM 的时候建议带上 `--enable-native-access=ALL-UNNAMED`：LWJGL 3.4 用 FFM 调原生库，不带的话 JDK 25 每次
> 启动都会警告"restricted methods"，以后的 JDK 会直接拦。

## 📱 平台支持矩阵

| 平台 | 状态 | 说明 |
|------|:----:|------|
| 🪟 Windows | ✅ | 主力测试平台（x64），gdx-md 天天在上面跑；arm64 的 natives 已带 |
| 🐧 Linux | 🧪 | natives 已带（x64 / arm64），没有系统验证过 |
| 🍎 macOS | 🧪 | natives 已带（x64 / arm64），没有验证过；窗口图标无效（与官方一致）；ANGLE 不支持 |
| 🌐 Web / 🤖 Android / 🍎 iOS | ❌ | 不做——这是桌面后端，别的平台继续用 libGDX 官方的后端 |

## 🖼️ 效果展示

> ⚠️ 下面的截图是 **gdx-md**：一个建在 libGDX + bs-ui 之上的 Markdown 编辑器，桌面端跑的就是本仓库的 `sdl3` 后端。
> **gdx-md 目前还没有开源**，这里只是借它看看这个后端撑起来的真实界面长什么样。

左右分栏，光标所在的块显示源码、其余渲染成排版后的样子（深色主题）：

![gdx-md：左右分栏，深色主题](docs/img/gdx-md-split-dark.png)

浅色主题：

![gdx-md：浅色主题](docs/img/gdx-md-split-light.png)

大纲侧栏和多页签（一份三千字的文档）：

![gdx-md：大纲侧栏与多页签](docs/img/gdx-md-outline.png)

表格、带"复制"按钮的代码块：

![gdx-md：表格与代码块](docs/img/gdx-md-table-code.png)

文本绘图卡片（Mermaid 流程图，可以直接在图和源码之间切）：

![gdx-md：Mermaid 图](docs/img/gdx-md-diagram.png)

阅读模式：

![gdx-md：阅读模式](docs/img/gdx-md-reading.png)

## 📦 引入

### 从 Maven Central 引（首发以后）

```groovy
repositories { mavenCentral() }

dependencies {
    implementation 'cn.pingyuanren:sdl3:0.2.14'   // 版本号以 Central 上的最新版为准
}
```

> 💡 Windows / Linux / macOS（x64、arm64）的 natives 已经作为 runtime 依赖带进来了，引一行就够。
> 只想给自己的平台带 natives，照 [LWJGL 的规矩](https://www.lwjgl.org/customize)按 classifier 排除掉其余的。

### 首发之前的临时办法：发到本机 mavenLocal

```bash
git clone https://github.com/authorZhao/gdx-backend.git
cd gdx-backend
./gradlew :sdl3:publishToMavenLocal
```

```groovy
repositories { mavenLocal() }        // 自己工程的 build.gradle 里加上

dependencies {
    implementation 'cn.pingyuanren:sdl3:0.2.13-SNAPSHOT'
}
```

### 从官方 lwjgl3 后端换过来（三步）

1. **换坐标**：把 `com.badlogicgames.gdx:gdx-backend-lwjgl3` 换成 `cn.pingyuanren:sdl3`。
   ⚠️ **两个不能同时引**：本仓库带着官方后端里那批不碰 GLFW 的类（包名没改），同时引会撞类。
2. **换启动类**：`Lwjgl3Application` / `Lwjgl3ApplicationConfiguration` → `SDL3Application` / `SDL3ApplicationConfiguration`。
3. **换窗口类**（用到多窗口才有）：`Lwjgl3Window` / `Lwjgl3WindowConfiguration` / `Lwjgl3WindowListener` → `SDL3Window` / `SDL3WindowConfiguration` / `SDL3WindowListener`。

其余的 libGDX 代码一行不用动：`Gdx.*`、`ApplicationListener`、Scene2D、`gdx-freetype`……都照旧。

## 🚀 快速上手

最小的窗口：

```java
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
        config.setLiveResizeRendering(true);     // 拖边框改窗口大小时画面实时跟随（可选）

        new SDL3Application(new ApplicationAdapter() {
            @Override
            public void render() {
                Gdx.gl20.glClearColor(0.09f, 0.10f, 0.12f, 1f);
                Gdx.gl20.glClear(GL20.GL_COLOR_BUFFER_BIT);
            }
        }, config);                              // 阻塞到窗口关掉
    }
}
```

几样这个后端才有的东西：

```java
// 输入法：组字中的文本由应用自己画（候选窗还是系统的）。这个得在 SDL 初始化以前定，所以写在配置里
config.setImeImplementedUi(SDL3ApplicationConfiguration.ImeImplementedUi.COMPOSITION);

// 声音走 SDL3 的音频设备，不开 OpenAL（缺省还是 OpenAL）
config.setAudioApi(AudioApi.SDL);

// 打开第二个窗口
SDL3WindowConfiguration win2 = new SDL3WindowConfiguration();
win2.setTitle("second");
win2.setWindowedMode(400, 300);
((SDL3Application) Gdx.app).newWindow(listener, win2);

// 原生文件对话框（阻塞到选完）
String path = Sdl3FileDialog.openFile(((SDL3Graphics) Gdx.graphics).getWindow().getWindowHandle(), "png", "jpg");

// 窗口置顶、系统是不是深色外观（这两个不在 libGDX 的 Graphics 接口里，要先转成 SDL3Graphics）
SDL3Graphics g = (SDL3Graphics) Gdx.graphics;
g.setAlwaysOnTop(true);
int theme = g.getSystemTheme();                  // 0 认不出来，1 浅色，2 深色
```

> 📚 配置项逐个说明、输入法、多窗口、拖放、两套音频、native-image 打包要注意的事、常见问题，见
> [docs/getting-started.md](./docs/getting-started.md)；各个版本改了什么、为什么这么定，见
> [docs/implementation-notes.md](./docs/implementation-notes.md)。

## 🎮 运行 Demo

```bash
git clone https://github.com/authorZhao/gdx-backend.git
cd gdx-backend
./gradlew :demo:run
```

demo 窗口里：`ESC` 退出，`F11` 全屏，`N` 开第二个窗口，`C` 切连续 / 非连续渲染，`O` 弹文件对话框，`B` 切无边框，`H` 显隐光标；
往窗口里打中文看输入法，拖文件进去看路径。左上角是一小块 Scene2D 面板（按钮、滑块、下拉框、文本框、拖放区）。

不出窗口、自动退出的冒烟（5 秒）：

```bash
./gradlew :demo:run -Dsdl3.autoExitSeconds=5
```

## 🧱 模块结构

| 模块 | 坐标 | 职责 |
|------|------|------|
| `sdl3` | `cn.pingyuanren:sdl3` | 🪟 **后端本体**：`SDL3Application`、窗口 / 图形 / 输入 / 剪贴板、`Sdl3FileDialog`、`audio`（两套音频）；外加从官方后端拷进来的 `com.badlogic.gdx.backends.lwjgl3.*` |
| `demo` | — | 🎪 测试 / 演示程序：交互 demo 和五个无头自检 |

## 🤝 和 bs-ui 的关系

| | bs-ui | gdx-backend |
|---|---|---|
| 管什么 | 界面组件（Bootstrap 风格的 Scene2D 控件、主题、字体、图表） | 平台层（窗口、事件循环、输入、输入法、音频） |
| 坐标 | `cn.pingyuanren:bs-ui-core` 等 | `cn.pingyuanren:sdl3` |
| 依赖谁 | libGDX | libGDX + LWJGL（SDL3 / OpenGL / OpenAL / stb） |
| 依赖对方吗 | ❌ | ❌ |
| 桌面平台靠什么 | 官方 lwjgl3 后端，或这个 `sdl3` 后端 | — |
| 许可 | MPL 2.0 | MPL 2.0 |

两个仓库是同一套做法：同一个 namespace（`cn.pingyuanren`）、同一种发布配置（`gradle/publish.gradle`）、同一份 MPL 2.0。
想给 bs-ui 的应用换上 SDL3，只要把启动类换成 `SDL3Application`，组件代码不用动。

## 🗺️ Roadmap

- 🐧 Linux / 🍎 macOS 上跑一遍自检，把平台矩阵里的 🧪 换成 ✅
- 🈶 候选窗由应用画（`SDL_EVENT_TEXT_EDITING_CANDIDATES`，独占全屏时用）
- 🖥️ 系统切深浅色时往外发事件（现在是应用隔一阵问一次 `getSystemTheme()`）
- 🧪 Vulkan 路径的可行性（调研见 [docs/vulkan-analysis.md](./docs/vulkan-analysis.md)）

## 🙏 致谢

- **[libGDX](https://libgdx.com/)** —— 跨平台游戏引擎，这个后端是接在它上面的；不碰 GLFW 的那部分代码也是从它的官方后端拷来的 🎮
- **[LWJGL](https://www.lwjgl.org/)** —— 3.4 起官方自带 SDL3 绑定，省掉了自己用 FFM 生成绑定的一大摊事 🪟
- **[SDL](https://www.libsdl.org/)** —— 窗口、事件、输入法、音频、文件对话框都是它做的 🔧
- **[bs-ui](https://github.com/authorZhao/bs-ui)** —— 同作者的 UI 组件库，gdx-md 的界面就是它画的；它的发布配置是这个仓库的蓝本 🎨

拷贝进源码的第三方代码和依赖的许可证明细见 [NOTICE](./NOTICE) 和
[docs/attribution-and-licenses.md](./docs/attribution-and-licenses.md)。

## 📄 License

本项目基于 **Mozilla Public License 2.0（MPL 2.0）** 🔓，允许商业使用、修改、分发，并允许与私有 / 闭源代码组合
（MPL 是文件级的弱 copyleft，义务只覆盖 `gdx-backend` 自己的源文件）。

**唯一核心义务**：如果你**修改了本项目的源文件**并对外分发（源码或可执行形式），这些被修改的文件必须以 MPL 2.0 提供源码。
未修改的文件没有任何开源义务。完整条款见 [LICENSE](./LICENSE)。

从 libGDX 拷进来的那 26 个文件（`com.badlogic.gdx.backends.lwjgl3.*`）不在 MPL 之列，它们是 **Apache 2.0**，版权头原样保留。
