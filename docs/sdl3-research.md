# gdx-backend 调研文档：SDL3 桌面后端

> 日期：2026-09-26
> 仓库：`gdx-backend`（与 bs-ui 平级的独立项目）
> 模块：`sdl3`（SDL3 后端）、`demo`（测试程序）

## 1. 背景与目标

bs-ui 是构建在 libgdx scene2d 之上的 Bootstrap 5 风格 UI 组件库，桌面端目前走
官方 `gdx-backend-lwjgl3`（GLFW）。GLFW 方案存在以下痛点，尤其是中文输入：

1. **IME（输入法）支持薄弱**：GLFW 只暴露 `glfwSetCharCallback`（已提交字符），
   没有组合输入（composition）中间态事件；Windows 上 CJK 候选窗定位支持也有限。
   libgdx 的 `Input` 接口更没有 IME 相关 API——做中文 UI 库（文本框）天然吃亏。
2. 平台层能力受制于 GLFW 的更新节奏（窗口管理、显示器、输入设备细节）。

目标：新建 `gdx-backend` 项目，实现基于 **SDL3** 的 libgdx 桌面后端
（窗口、事件循环、键鼠输入、IME、剪贴板、光标、多窗口、高 DPI），
渲染继续用 LWJGL OpenGL 绑定，音频复用 OpenAL。**只做桌面版本。**

## 2. 调研结论速览（TL;DR）

| 问题 | 结论 |
|------|------|
| LWJGL 有 SDL3 绑定吗？ | **有，官方自带**。LWJGL **3.4.0**（2026-01-18）新增 SDL3 绑定：`org.lwjgl:lwjgl-sdl`，包 `org.lwjgl.sdl`。3.4.1（2026-02-03）内置 SDL **3.4.1** |
| 还需要用 Java 22 FFM 自己生成绑定吗？ | **不需要**。直接依赖 `lwjgl-sdl` 即可。LWJGL 3.4.x 自身在 JDK 25+ 默认启用 FFM 后端（不再走 JNI/sun.misc.Unsafe），运行于 Java 25 时天然吃到 FFM |
| libgdx 用什么版本？ | **1.14.2**。注意 1.14.x 桌面后端坐标是 `com.badlogicgames.gdx:gdx-backend-lwjgl3` |
| Java 版本？ | **JDK 25+**（与 bs-ui 桌面模块一致；也是 LWJGL FFM 后端默认启用的门槛） |
| 移植量大吗？ | 中等。GLFW 耦合的类需要重写（Application/Window/Input/Graphics/Clipboard/Cursor），GL/Audio/Files/Net 可复用。详见第 5、7 节 |
| 最大技术收益 | SDL3 原生 IME 组合输入事件（`SDL_TextEditingEvent` / `SDL_TextEditingExtEvent` / `SDL_TextInputEvent` / `SDL_SetTextInputProperties`），可做正规的中文输入体验 |

## 3. LWJGL 3.4.x 现状（SDL3 绑定）

### 3.1 版本时间线

| 版本 | 日期 | 与本项目相关的要点 |
|------|------|--------------------|
| 3.4.0 | 2026-01-18 | **新增 SDL3 绑定**（SDL 3.4.0）；新增 RenderDoc、libspng 绑定；**新增 FFM 后端**（downcall/upcall/off-heap 全走 FFM，JDK 25+ 默认启用；完整支持 `--sun-misc-unsafe-memory-access=deny`）；新增 Runtime Bindings Generator（`org.lwjgl.system.ffm`，JDK 25+，preview API，可自定义运行时绑定） |
| 3.4.1 | 2026-02-03 | **SDL 更新到 3.4.1**（pre-release）；Windows 共享库回退 VS2022 构建（修 #1005 类问题）；Assimp 6.0.3、harfbuzz 12.3.2、OpenAL Soft 1.25.1、Vulkan 1.4.342 |

其他值得注意的 3.4.0 变更：

- **绑定不再附 javadoc 形式的 API 文档**，只保留：native struct 定义、downcall/upcall
  函数签名、以及每个模块 `package-info` 里的官方文档/仓库链接。查 SDL3 用法以
  [SDL3 官方 wiki](https://wiki.libsdl.org/SDL3) 为准。
- **移除的绑定**：`lwjgl-cuda`、`lwjgl-libdivide`、`lwjgl-meow`、`lwjgl-nanovg`
  （仅 Blendish/OUI 部分）、`lwjgl-openvr`、`lwjgl-ovr`、`lwjgl-sse`、`lwjgl-tootle`。
  对本项目无影响（我们只用 core/sdl/opengl/openal/stb）。
- Linux 最低 glibc 2.28（x86_64）；Windows 构建器 VS2026（3.4.1 回退 VS2022）。

### 3.2 `lwjgl-sdl` 模块形态

- Maven 坐标：`org.lwjgl:lwjgl-sdl`（BOM：`org.lwjgl:lwjgl-bom`），natives 按
  `natives-windows` / `natives-linux` / `natives-macos`（及各自 arm64）提供。
- Java 包：`org.lwjgl.sdl`，遵循 LWJGL「C 头文件 → Java 类」的拆分惯例
  （例如 `SDLInit` 对应 `SDL_init.h` 的 `SDL_Init` / `SDL_InitSubSystem`，
  `SDL` 对应主头文件；`SDL_video.h`、`SDL_events.h`、`SDL_clipboard.h`、
  `SDL_mouse.h`、`SDL_keyboard.h` 等同理拆类，以
  [javadoc.lwjgl.org/org/lwjgl/sdl](https://javadoc.lwjgl.org/org/lwjgl/sdl/package-summary.html) 为准）。
- struct（如 `SDL_Event`、`SDL_Window` 事件子结构）与回调 upcall 均为标准 LWJGL
  struct/callback 风格，与 `org.lwjgl.glfw` 使用体验一致。

### 3.3 Java 版本要求

| 运行时 | 行为 |
|--------|------|
| JDK 8 ~ 24 | 经典 JNI 后端（liblwjgl.so/dll 内 JNI），功能完整 |
| **JDK 25+** | **FFM 后端默认启用**：downcall/upcall/堆外内存全部走 FFM API，无 JNI、无 sun.misc.Unsafe |
| 任意 + `org.lwjgl.system.ffi=...` | 可显式切换后端（详见 LWJGL FFM Guide） |

项目统一 **JDK 25**（`compileJava.options.release.set(25)`，与 bs-ui lwjgl3 模块一致）。
用户提出的「Java 22 FFM」路线已无必要——FFM 在 JDK 22 定稿（JEP 454），LWJGL 3.4
直接可用且默认在 25 启用，无需自写任何绑定代码。

### 3.4 已知问题（绑定成熟度）

- 绑定 2026-01 才发布，生态使用量尚小，坑位还在暴露期。已知例：
  [LWJGL #1138](https://github.com/LWJGL/lwjgl3/issues/1138) `SDL_SetCursor`
  绑定不接受 NULL cursor（SDL 本身支持传 NULL）。**3.4.3 已修**。
- 内嵌的 SDL 3.4.1 在 SDL 侧是 pre-release 版本；若遇 SDL 行为异常，可先用
  `Configuration.SDL_LIBRARY_NAME`（LWJGL 惯例）指向自编译的 SDL3 动态库排查。
  （2026-11-26 已升 LWJGL 3.4.3，内嵌 SDL 3.4.14 正式版，预发布风险关闭。）
- 缓解策略：demo 模块常驻最小验证集（窗口/GL/事件/IME 冒烟），升级 LWJGL 时回归。

## 4. libgdx 版本现状

- **1.14.2** 为本项目采用版本（2026-09-26 定版；bs-ui 当时在 1.14.1）。
- 1.14.0 相对 1.13.x 有破坏性变更（对象池相关，gaiasky 等下游项目迁移记录可证）；
  本项目从零开始写 1.14.x API，无历史包袱。
- 1.14.x 桌面后端 artifact 名为 `com.badlogicgames.gdx:gdx-backend-lwjgl3`
  （旧名 `gdx-lwjgl3`）。本项目**不依赖**该 artifact（避免连带 GLFW natives），
  仅依赖 `com.badlogicgames.gdx:gdx` 核心接口。
- 参考源码：bs-ui 内 vendored 了一份 1.14.1 的
  `lwjgl3/src/main/java/com/badlogic/gdx/backends/lwjgl3/Lwjgl3Application.java`
  （Apache 2.0 头保留），是近距离学习 1.14.x 后端内部结构的现成材料。

## 5. lwjgl3 后端架构解剖（替换面分析）

`gdx-backend-lwjgl3` 的类按 GLFW 耦合度分三档：

### A. 强耦合 GLFW —— 必须重写（SDL3 对应实现）

| 原类（lwjgl3 后端） | 职责 | SDL3 新类（计划） |
|---|---|---|
| `Lwjgl3Application` | 主循环、GLFW init、错误回调、多窗口管理、生命周期、runnables、preferences、exit | `SDL3Application` |
| `Lwjgl3ApplicationConfiguration` / `Lwjgl3WindowConfiguration` | 窗口/GL/音频参数 | `SDL3ApplicationConfiguration` 等 |
| `Lwjgl3Window` | 单窗口封装：GLFW window handle、图标、标题、位置尺寸、vsync、focus/事件回调挂载 | `SDL3Window` |
| `Lwjgl3Graphics`（含 GL20/30/…45 包装的基类） | 显示器枚举、视频模式、GL 上下文参数、`GLVersion` 解析 | `SDL3Graphics`（GL 包装类可改造复用） |
| `Lwjgl3Input` | 键盘/鼠标/滚轮/字符输入、光标捕获、触屏模拟（`touchEventForMouse`） | `SDL3Input`（+ IME 扩展） |
| `Lwjgl3Cursor` / `Lwjgl3CursorSystem`? | 光标创建与设置（标准光标、位图光标） | `SDL3Cursor` |
| `Lwjgl3Clipboard` | 剪贴板读写 | `SDL3Clipboard` |
| `Lwjgl3NativesLoader` | 加载 GLFW natives | 不需要（LWJGL BOM natives 自带） |

### B. 零 GLFW 依赖 —— 可直接搬（保留 Apache 2.0 版权头）

- `Lwjgl3Files`（`FileType` 路径解析，内部用 `SharedLibraryLoader`/AWT 检测）
- `Lwjgl3Net`（`Net` 的 HttpZipCodePost... 基于 HttpURLConnection，无 native）
- `audio/` 子包（`OpenALLwjgl3Audio`、`OpenALSound/Music`、stb_vorbis 解码）
- `Sync`（帧率限制的 sleep 自旋，纯 Java）
- `Lwjgl3Preferences`（文件存储）

### C. GL 层 —— 换上下文来源后可复用

- `Lwjgl3GraphicsGL20/30/…/45` 只是把调用转发给 `org.lwjgl.opengl.GL*`，
  不碰 GLFW。SDL3 路线：`SDL_GL_CreateContext` + `SDL_GL_MakeCurrent` 之后
  照常 `GL.createCapabilities()`，这些包装类几乎原样可用。
- ANGLE（macOS Metal）路径可后置，甚至不做（bs-ui 只发桌面三平台可接受原生 GL）。

> 先例：libgdx 历史上的 `gdx-backend-jglfw`（基于 badlogic 的 jglfw）证明了
> 「GLFW → 其他窗口库」换心手术的可行性；SDL3 文档与生态远好于 jglfw。

## 6. GLFW ↔ SDL3 能力映射表

实现 `SDL3*` 类时的 API 对照（LWJGL 类名以 `org.lwjgl.sdl` 实际为准）：

| 功能 | GLFW（现状） | SDL3（目标） |
|---|---|---|
| 初始化 | `glfwInit()` + `glfwInitHint` | `SDL_Init(SDL_INIT_VIDEO \| SDL_INIT_GAMEPAD?)`；错误经 `SDL_GetError` + `SDL_SetLogPriorities` |
| 窗口创建 | `glfwCreateWindow` + window hints | `SDL_CreateWindow(title, w, h, flags)`（`SDL_WINDOW_OPENGL \| SDL_WINDOW_HIGH_PIXEL_DENSITY \| …`） |
| GL 上下文 | `glfwCreateWindow` hint 版本 + `glfwMakeContextCurrent` | `SDL_GL_SetAttribute`（profile/version）→ `SDL_GL_CreateContext` → `SDL_GL_MakeCurrent` |
| 交换缓冲/vsync | `glfwSwapBuffers` / `glfwSwapInterval` | `SDL_GL_SwapWindow` / `SDL_GL_SetSwapInterval` |
| 事件泵 | `glfwPollEvents()` 后 GLFW 内部派发注册的回调 | `while (SDL_PollEvent(&e)) switch (e.type)` 主动派发（无回调注册，模型更简单） |
| 显示器/视频模式 | `glfwGetMonitors` / `glfwGetVideoMode(s)`（`GLFWMonitor` 指针） | `SDL_GetDisplays`（`SDL_DisplayID`）/ `SDL_GetDesktopDisplayMode` / `SDL_GetFullscreenDisplayModes` |
| 键盘状态 | `glfwGetKey` / `glfwGetKeyName` | `SDL_GetKeyboardState` / `SDL_GetKeyFromScancode` + `SDL_GetKeyName`（注意 scancode↔keycode 双体系，libgdx 需要 keycode 映射表） |
| 修饰键/锁键 | `glfwGetKey` with `MOD_*` | `SDL_GetModState` / `SDL_GetKeyboardModifierState`；CapsLock/NumLock 状态在 event.modifiers 里 |
| 鼠标位置/按钮 | `glfwGetCursorPos`（double） | `SDL_GetMouseState(float* x, float* y)`（**SDL3 鼠标坐标是 float**） |
| 相对鼠标（FPS 相机） | `glfwSetInputMode(RAW_MOUSE_MOTION)` + `glfwGetInputMode` | `SDL_SetWindowRelativeMouseMode(window, true)`（窗口级 API） |
| 光标 | `glfwCreateStandardCursor` / `glfwCreateCursor` / `glfwSetCursor` | `SDL_CreateSystemCursor` / `SDL_CreateCursor` / `SDL_SetCursor`（注意 #1138：NULL cursor 绑定坑） |
| 剪贴板 | `glfwSetClipboardString` / `glfwGetClipboardString` | `SDL_SetClipboardText` / `SDL_GetClipboardText`（**返回堆内存，需 `SDL_free`**） |
| 文本输入 | `glfwSetCharCallback`（只有提交结果） | `SDL_TextInputEvent`（提交）；**`SDL_TextEditingEvent` / `SDL_TextEditingExtEvent`（组合中间态：文本、光标、选区长度）** |
| IME 控制 | 无（候选窗定位基本不可控） | `SDL_StartTextInput(window)` / `SDL_StopTextInput` / **`SDL_SetTextInputProperties`**（候选窗跟随 rect、自动显示开关等） |
| 高 DPI | `glfwGetWindowContentScale` | `SDL_GetWindowDisplayScale` / `SDL_GetWindowPixelDensity`；坐标一律「像素坐标」语义，需与 libgdx 的逻辑坐标换算对齐 |
| 窗口图标 | `glfwSetWindowIcon`（GLFWimage） | `SDL_SetWindowIcon(SDL_Surface*)` |
| 拖放 | `glfwSetDropCallback`（需 init hint） | `SDL_DropEvent` / `SDL_DropTextEvent` 等（SDL3 免 init 子系统） |
| 多窗口 | 原生支持（每窗口独立 context） | 原生支持（`SDL_Window*` + 每窗口 `SDL_GLContext`） |
| 显示链接/隐藏 | `glfwShowWindow` 等 | `SDL_ShowWindow` / `SDL_HideWindow` 等，基本一一对应 |

**事件模型转换要点**：GLFW 是「注册回调」，SDL3 是「轮询 union 结构体」。
`SDL3Application` 主循环 = `SDL_PollEvent` 排空事件 → 按 `e.type` 分派给
`SDL3Window`/`SDL3Input` 的处理器；这比 GLFW 回调模型更直白，天然多窗口
（按 `e.window.winID` 路由）。

## 7. 推荐架构与实施策略

### 7.1 模块与依赖

```
gdx-backend/
├── sdl3/    → api: gdx；implementation: lwjgl{,-sdl,-opengl,-openal,-stb} + 三平台 natives
└── demo/    → implementation: :sdl3, gdx（application 插件，冒烟/回归程序）
```

不依赖 `gdx-backend-lwjgl3`，避免 GLFW natives 混入 classpath；
`Files/Net/audio/Sync/Preferences` 从 libgdx 源码**复制改造**（Apache 2.0，
保留原始版权头，按 bs-ui vendored 惯例）。

### 7.2 核心类骨架（M1 起步时的落地顺序）

```
cn.pingyuanren.gdx.backends.sdl3
├── SDL3Application                 // 主循环 + SDL_Init + 生命周期 + runnables
├── SDL3ApplicationConfiguration    // window/GL/audio 参数（仿 Lwjgl3 精简）
├── SDL3Window                      // SDL_Window + SDL_GLContext + 事件处理入口
├── SDL3Graphics                    // 显示器/视频模式 + GLVersion + GL 包装挂载
├── SDL3Input                       // 键鼠/滚轮/文本 → Input 接口；IME 扩展
├── SDL3Clipboard / SDL3Cursor
├── SDL3Files / SDL3Net             // vendored 改名
└── audio/                          // vendored OpenAL 音频栈
```

### 7.3 IME 扩展接口（本项目的差异化价值）

libgdx `Input` 接口没有 composition 概念，设计后端侧扩展（不进 gdx 核心接口）：

```java
// 示意：文本编辑组合状态（对应 SDL_TextEditingEvent）
public interface Sdl3TextInputEditor {
    void onTextEditing(String composition, int cursor, int selectionLength); // 组合中
    void onTextInput(String text);                                          // 提交
}
// SDL3Input 提供：setInputRectangle(x,y,w,h)（喂给 SDL_SetTextInputProperties，
// 候选窗跟随）、enableTextInput(boolean)（Start/StopTextInput）
```

bs-ui 的 `BsTextField`/`BsTextArea` 后续消费该接口实现正规中文输入。

### 7.4 主循环伪代码

```
SDL_Init(VIDEO)
window = SDL_CreateWindow(...); SDL_GL_CreateContext(window)
GL.createCapabilities()
loop:
    while SDL_PollEvent(e): dispatch(e)      // 窗口/输入/IME/拖放
    SDL_GL_MakeCurrent(window)               // 多窗口时切换
    listener.render(); graphics.frameTime...
    SDL_GL_SwapWindow(window)
    sync.tick()
cleanup: SDL_GL_DestroyContext / SDL_DestroyWindow / SDL_Quit
```

macOS 注意：与 GLFW 相同，主线程约束依旧（demo 的 run 任务保留
`-XstartOnFirstThread`）。

## 8. 风险与开放问题

| # | 风险/问题 | 影响 | 缓解 |
|---|---|---|---|
| 1 | `lwjgl-sdl` 绑定年轻（2026-01 发布），API 缺口/签名坑未知（如 #1138） | 中 | demo 冒烟集常驻；必要时升级 LWJGL 或 `Configuration.SDL_LIBRARY_NAME` 换自编译 SDL |
| 2 | 内嵌 SDL 3.4.1 是 pre-release | 低（已关闭：2026-11-26 升 LWJGL 3.4.3 = SDL 3.4.14 正式版） | 关注 SDL 3.4 正式版与 LWJGL 3.4.2+ |
| 3 | SDL3 语义差异：float 鼠标坐标、像素坐标 vs 逻辑坐标、scancode/keycode 双体系、时间戳（SDL_GetTicks ns） | 中 | 集中在 `SDL3Input`/坐标换算层处理，单元测试对齐 libgdx 语义 |
| 4 | libgdx `Input` 无 IME 接口 | 设计约束 | 后端扩展接口（7.3），不魔改 gdx |
| 5 | GL 上下文属性差异（SDL_GL_SetAttribute 的 profile/版本行为） | 低 | demo 里先跑 GL33 三角形验证 |
| 6 | 剪贴板内存需 `SDL_free`、`SDL_GetClipboardText` UTF-8 转换 | 低 | 封装在 `SDL3Clipboard` 单点 |
| 7 | 多窗口 + 每窗口独立 GL context 的 makeCurrent 开销/状态污染 | 低 | 单窗口场景（bs-ui 主用法）优先保真 |
| 8 | 「Java 22 FFM 自制绑定」备选路线的放弃理由需存档 | — | 见本表上方结论：官方绑定已存在，FFM 后端 JDK25 默认启用 |

## 9. 里程碑

| 阶段 | 内容 | 验收 |
|------|------|------|
| **M0** | 仓库骨架 + 本调研文档（本提交） | `./gradlew build` 通过 |
| **M1** | `SDL3Application` 最小闭环：SDL_Init → 窗口 → GL 上下文 → 清屏/三角形 → 事件循环退出 | demo 画出三角形，ESC 退出 |
| **M2** | 键鼠/滚轮/光标/剪贴板 → `Input`/`Clipboard` 接口对齐 lwjgl3 行为 | demo 交互冒烟 |
| **M3** | **IME**：TextInput/TextEditing 事件 + 扩展接口 + 候选窗跟随 | 中文输入法在 demo 文本区组合输入正确 |
| **M4** | 完整 `Application` 生命周期：多窗口、高 DPI、vsync/帧率、图标、拖放、preferences、音频（OpenAL vendored） | `ApplicationListener` 全回调走通 |
| **M5** | bs-ui 接入：demo 换 bs-ui `WinSettingsLauncher` 内容在 SDL3 后端运行 | bs-ui 组件库整体可用 |

## 10. 参考资料

- LWJGL 3.4.0 发布说明：<https://github.com/LWJGL/lwjgl3/blob/master/doc/notes/3.4.0.md>
- LWJGL 3.4.1 发布说明：<https://github.com/LWJGL/lwjgl3/blob/master/doc/notes/3.4.1.md>
- `org.lwjgl.sdl` javadoc（3.4.2-snapshot）：<https://javadoc.lwjgl.org/org/lwjgl/sdl/package-summary.html>
- `org.lwjgl:lwjgl-sdl` Maven Central：<https://central.sonatype.com/artifact/org.lwjgl/lwjgl-sdl>
- SDL_SetCursor NULL 绑定问题：<https://github.com/LWJGL/lwjgl3/issues/1138>
- SDL3 官方文档：<https://wiki.libsdl.org/SDL3>
- libgdx 仓库（lwjgl3 后端参考）：<https://github.com/libgdx/libgdx>
- bs-ui vendored 1.14.1 后端源码：`bs-ui/lwjgl3/src/main/java/com/badlogic/gdx/backends/lwjgl3/Lwjgl3Application.java`
