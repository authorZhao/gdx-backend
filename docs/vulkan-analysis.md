# OpenGL → Vulkan 切换成本分析（gdx-backend-sdl3 语境）

> 2026-09-26。只分析不写代码。核心问题：SDL3 宣称的"渲染后端可切换"在 libgdx 架构下值多少钱，
> 以及影响最小的切换路径。

## 先泼冷水：SDL3 在这件事里的真实角色

SDL3 提供的是**窗口 + 表面（surface）+ 上下文创建**，不是渲染本身：

- OpenGL 路径：`SDL_GL_CreateContext`（现用）
- Vulkan 路径：`SDL_Vulkan_CreateSurface`（给你一个跨平台 VkSurfaceKHR）+ loader 入口

渲染 API 本身（GL 调用、着色器、管线）**完全在 libgdx 层**。SDL 只省掉每个平台
~200 行的 instance/surface 创建样板。**换 Vulkan 的成本 95% 不在 SDL 层**——
而 libgdx 的渲染栈是深度 GL 中心的：

- `GL20/GL30/31/32` 接口 = OpenGL 的 Java 镜像（我们复用的 Lwjgl3GL20/30 就是直转发生器）
- `SpriteBatch / Mesh / Texture / ShaderProgram / FrameBuffer` 全部基于 GL 状态机模型
- scene2d / bs-ui 建立在这套之上；GLSL 着色器、bind 点、FBO、立即模式假设无处不在

## 三条路径的成本/影响对比

### 路径 A：libgdx 渲染栈直改 Vulkan —— 成本：数人月起步，不建议

- SpriteBatch/Mesh/Texture/ShaderProgram/FrameBuffer 全部重写：
  GL 状态机 → 显式管线（pipeline 对象）、命令缓冲、内存分配/同步、渲染通道（render pass）
- GLSL → SPIR-V 编译链；每帧的动态 uniform → descriptor set 管理
- bs-ui 所有 GL 依赖点适配（Batch 换血，ShaderProgram API 形态完全不同）
- 等于重写 libgdx 渲染层。libgdx 官方讨论多年未做，社区尝试（gdx-vulkan 类）均停更——
  **这不是"切后端"，是"换引擎的渲染半边"**

### 路径 B：ANGLE-on-Vulkan —— 成本：小，影响最小 ✅ 推荐

**ANGLE**（Google，Chrome/Android 同款）把 GLES 翻译到 Vulkan/D3D/Metal：

- **libgdx 侧零改动**：GL20/ES 接口照旧（LWJGL 有 GLES 绑定），SpriteBatch/scene2d/bs-ui 无感
- **gdx-backend 侧改动 ~200-300 行**：GL 上下文创建从 `SDL_GL_*` 换成 ANGLE 的 EGL
  （`eglGetPlatformDisplay(EGL_PLATFORM_ANGLE_ANGLE)` + 从 SDL 窗口句柄建 `eglCreateWindowSurface`，
  Windows 上完全可行——EGL window surface 直接包 hwnd）
- **附带红利（对我们尤其重要）**：
  - swapchain 由 ANGLE 管理 → **随窗口 resize 自动重建 → 拖动黑边问题大概率直接消失**
  - GL 状态机/驱动兼容性问题转由 ANGLE 兜底（Chrome 级工程质量）
- **代价**：
  - GLES 子集（无 desktop GL 4.x——bs-ui/scene2d 用不到，GL20 接口本来就够）
  - 翻译层开销约 5-10%（ANGLE 很快，UI 场景无感）
  - 引入 ANGLE 二进制（~10MB dll）；macOS 上走 Metal（反而是优势）
- 官方 GLFW 后端已有同类先例：`GLEmulation.ANGLE_GLES20` + gdx-backend-lwjgl3-angle 扩展
  （我们 SDL3 后端目前砍掉了 ANGLE 枚举——补一个 EGL 上下文提供者即可）

### 路径 C：混合（GL 窗口 + Vulkan 离屏计算）—— 特定场景可用

UI 走 GL，计算密集模块（视频/粒子/大 buffer）走 Vulkan 离屏 device + 导入 GL 纹理
（VK_EXT_external_memory + GL interop）。适合"局部提速"，不是渲染栈迁移。成本中，
仅当有明确计算需求才值得。

## "影响最小"的切换设计（如果做）

分层抽象，动上下文不动渲染接口：

```
[业务/bs-ui/scene2d]           不动（依赖 GL20 接口）
[libgdx GL20 接口]              不动
[上下文提供者] ← 唯一改动点
   ├─ WGL 路径（现 SDL_GL_*，默认）
   └─ ANGLE-EGL 路径（GLES over Vulkan，config 一个枚举切换）
[SDL3 窗口/事件/输入/IME]      不动（本项目的价值层）
```

切换 = `config.useANGLE()` 一个开关 + ANGLE dll 到 classpath。
对 bs-ui、java-decompile、demo：**零代码改动**。

## 结论

| 问题 | 答案 |
|---|---|
| SDL3 的"渲染后端可切换"值多少 | 窗口/surface 层的便利（省几百行），渲染本身的切换成本在 libgdx 层，SDL 帮不上 |
| 直改 Vulkan 值不值 | 不值（数人月 + 生态停更先例） |
| 影响最小的 Vulkan 路径 | **ANGLE-on-Vulkan**：后端 ~300 行 + 一个开关，业务零改动，顺带可能治好拖动黑边 |
| 建议时机 | 拖动黑边成为刚需痛点、或需要 macOS Metal 出路时，路径 B 一周内可验证 |

一句话：**"可切换渲染后端"的正确打开方式不是把 libgdx 搬上 Vulkan，而是在上下文层插 ANGLE——
SDL3 管窗口，ANGLE 管 Vulkan，libgdx 以为自己在用 GL。**
