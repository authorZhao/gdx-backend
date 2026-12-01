# SDL3 vs GLFW：基于 gdx-backend 实战的对比分析

> 2026-09-26，基于 gdx-backend-sdl3 开发全过程（对齐官方 gdx-backend-lwjgl3 平替 + java-decompile 实测）。
> 所有"实战"标注均来自真实踩坑，非文档推断。
> 2026-12-01 更正：第 2 节（拖动 resize）和第 5 节（事件回调的线程）各补了一段更正——
> 当年"三轮全失败、环境硬限制"的结论不成立，第四轮做成了。

## 总评

| 维度 | GLFW (3.3.x/3.4) | SDL 3.4.x（LWJGL 3.4.1 时为预发布 3.4.1，现 3.4.14） | 判定 |
|---|---|---|---|
| 成熟度/稳定性 | ★★★★★ 十年打磨，Java 生态标配 | ★★★☆ 3.4 线快速迭代，绑定 2026-01 才进 LWJGL | GLFW |
| IME/中文输入 | ★☆ 仅 char callback（无组合事件） | ★★★★★ TextEditing/TextInput/Area 全套 | **SDL3（本项目动机）** |
| 文件对话框 | 无（需第三方 NFD） | ★★★★ 内置 open/save/folder | SDL3 |
| 拖动 resize 观感 (Win) | ★★★★ 冻结但 DWM 拉伸旧帧不黑 | 默认冻结会黑边；开 `setLiveResizeRendering(true)` 后拖动中实时跟随（2026-12-01 加，实机拖过一台） | 持平 |
| 全屏切换 | ★★★★ 同步阻塞，语义直观 | ★★★ 异步 promise，需封装同步等待 | GLFW |
| 高 DPI 模型 | ★★★ content scale 单一 | ★★★★ scale/pixel density 分离更现代 | 持平 |
| 事件模型 | callback 注册式，简单可预测 | 队列轮询 + filter/watch，统一但多线程雷 | GLFW |
| 平台抽象广度 | 窗口+输入+GL，小而精 | 窗口+输入+手柄+触摸+传感器+音频+对话框 | SDL3（按需） |
| 文档/社区 | 精准小文档 | wiki 全面但版本间变动频繁 | 持平 |
| libgdx 生态 | 官方后端 | 无官方后端（本项目在补） | GLFW |

## 关键差异详解

### 1. IME（本项目存在的决定性理由）

- **GLFW**：只有 `glfwSetCharCallback`（提交后的字符），**无组合输入中间态**。做 CJK 文本框，
  preedit/候选窗定位完全不可控。libgdx 的 `Input` 接口也没有 IME API——桌面后端族的共同空白。
- **SDL3**：`SDL_TextEditingEvent`（组合态）+ `SDL_TextInputEvent`（提交）+
  `SDL_SetTextInputArea`（候选窗跟随区域）+ `SDL_HINT_IME_IMPLEMENTED_UI`（系统原生/SDL/应用三档 UI）。
  实测：候选窗可跟随点击点、组合文本可实时上抛（demo 与 java-decompile 已验证）。
- **结论**：中文 UI 库（bs-ui 场景）没有第二条路。

### 2. Windows 拖动 resize（SDL3 的已知回退，本项目挂起项）

- **GLFW**：模态循环阻塞主循环（画面冻结），但 **DWM 把旧帧拉伸到新窗口**——不黑，观感可接受。
- **SDL3**：同样模态阻塞，但 DWM **不拉伸** SDL 窗口的旧帧；且实测 NVIDIA 驱动的交换链
  不随窗口重建（`SwapBuffers` 直调、`wglMakeCurrent` 重绑、`SDL_GL_SwapWindow` 均无效），
  表现为内容裁剪+黑区。
- 三轮实时渲染尝试（event watch / 消息钩子 / wndproc 子类化 FFM）全部失败，已回滚到
  “拖动冻结、松手立即精确刷新”基线。**这是环境组合的硬限制**（SDL3 无官方路径 + 驱动不配合）。
- 缓解预期：升级 SDL/LWJGL 后可 revisit；或等 SDL 官方补 resize 期间的呈现方案。
- **更正（2026-12-01，升到 LWJGL 3.4.3 / SDL 3.4.14 之后重做）**：上面"三轮全部失败、环境硬限制"的结论
  不成立，第四轮做成了——`setLiveResizeRendering(true)`（默认关），实机拖边框不再黑。回看前三轮：
  - 当年 event watch 那版记的"display 线程的 upcall 会崩"找不到依据：Windows 的窗口代码里没有这样的线程，
    全屏切换的事件是 `SDL_SetWindowFullscreen` 在调用者线程上自己发的（SDL 3.4.14 `SDL_windowswindow.c`）。
    多半是同线程重入——切全屏的调用栈里同步触发了尺寸消息，监视器跟着被调，在改到一半的窗口上渲染。
  - 消息钩子"不在拖动路径上"也不对：3.4.14 的窗口过程在模态循环里会调钩子。不过钩子跑在 SDL 处理这条
    消息之前，那时 SDL 记的窗口尺寸还没更新。
  - 后端里另有一个坑（同日修掉）：主循环里没接住的异常会让清理做两遍、同一块 native 内存释放两次，进程
    无声地死掉、没有异常栈。当年的"即崩"可能也有它一份。
  - 现在的做法守的几条：只在主循环正卡在 `SDL_PollEvent` / `SDL_WaitEventTimeout` 里时出帧；全屏窗口不出帧；
    回调里接住异常；SDL 派发监视器时持有不可重入的锁，回调里不能再推事件。自检 `LiveResizeSelfCheck` 53 项。
  - 没验的：别的显卡、全屏来回切时拖动、多窗口。

### 3. 全屏切换模型

- **GLFW**：同步阻塞——`glfwSetWindowMonitor` 返回即完成，应用代码直觉。
- **SDL3**：异步 promise（SDL 内部 display 线程执行转换）——直接返回后立刻渲染/查询会竞态崩溃
  （实战：F11 连按崩溃的根源之一）。必须封装"等待 ENTER/LEAVE_FULLSCREEN 事件"转同步语义（已做）。
- 设计上 SDL3 更现代（不卡主循环），但对游戏框架的后端封装是额外复杂度。

### 4. 绑定质量（LWJGL）

- **GLFW**：LWJGL 绑定多年，与 natives 版本严格对齐。
- **SDL3**：LWJGL 3.4.0 新增。~~实测存在 pre-release 头文件与 natives DLL 的 `SDL_Event` 尺寸偏差——
  `SDL_PollEvent` 越界写导致堆损坏（0xc0000374，崩点漂移极难定位；已用分配 padding 规避）。~~
  **更正（2026-11-26，升 LWJGL 3.4.3 时实测）**：3.4.1 与 3.4.3 的绑定 `SDL_Event.SIZEOF` 都是 128，
  DLL 的 `SDL_PollEvent` 也恰好写 128 字节（SDL 3.4 头文件 union 自带 `Uint8 padding[128]`），
  **不存在尺寸偏差**；当时堆损坏的真实根因未确认（可能来自 SDL 3.4.1 预发布版自身）。代码里的 +128 余量保留作防御。
  另有 API 严格性 surprise（如对话框 filter pattern 校验禁止 `*.png` 语法，只接受纯扩展名）。
- **结论**：SDL3 绑定可用但需防御性写法。

### 5. 事件回调的线程安全

- **GLFW**：callback 全部主线程，无歧义。
- **SDL3**：`SDL_AddEventWatch`/filter 的回调**可能在 SDL 内部线程**（如全屏转换的 display 线程）
  触发——upcall 进 JVM 即崩（实战确认，即使回调只 return true）。多窗口 GL current 的销毁顺序
  也有讲究（销毁 thread-current 的 context 会挂起）。
- **更正（2026-12-01）**：上一条不成立。Windows 上没有"display 线程"，全屏转换是同步的（见第 2 节的更正）。
  `SDL_AddEventWatch` 的回调跑在触发事件的线程上，窗口事件就是主线程；LWJGL 3.4.3 上 upcall 进 JVM 没有
  问题（自检 53 项）。真正要当心的是两件事：回调里出帧必须避开"应用自己调 SDL 改窗口"的调用栈（同线程
  重入），以及派发监视器时 SDL 持有一把不可重入的锁——回调里再推事件、增删监视器都会死锁。另：LWJGL 3.4 里
  回调对象的 `address()` 每调一次新建一个 native 闭包，加、删、释放要配合存下来的地址用 `n` 版本。

### 6. 我们白拿的 SDL3 红利

- **文件对话框**：`Sdl3FileDialog`（open/save/folder）替代 lwjgl-nfd 依赖（java-decompile 已切换）。
- **文件拖放**：`filesDropped` 原生事件（GLFW 版 libgdx 需要 render 里手工钩 `glfwSetDropCallback`）。
- **autoIconify** 可模拟、光标可见性 API 完整（`SDL_ShowCursor`/`HideCursor` 在 SDL3 是设置函数）。
- 未来可选：手柄（SDL_Gamepad）、触摸、传感器——GLFW 都没有或很弱。

## 选型结论（对 gdx-backend-sdl3）

- **保留价值**：IME + 对话框 + 拖放是 GLFW 给不了的硬需求；对 libgdx 生态是填补官方空缺。
- **代价**：Windows 拖动 resize 观感回退（挂起项）、绑定成熟度风险（已踩已修）、
  全屏/事件封装复杂度（已完成）。
- **建议**：bs-ui 类中文 UI 项目 → SDL3 后端明确更优；纯英文游戏且在意 resize 观感 → 官方 GLFW 后端仍是稳妥解。
