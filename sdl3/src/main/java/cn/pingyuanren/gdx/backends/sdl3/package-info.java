/**
 * libgdx 桌面后端：基于 SDL3（替代 GLFW）的窗口、事件与输入实现。
 *
 * <p>底层绑定使用 LWJGL 3.4+ 的 {@code org.lwjgl:lwjgl-sdl} 模块（{@code org.lwjgl.sdl} 包），
 * 渲染仍走 LWJGL OpenGL 绑定，音频复用 OpenAL。</p>
 *
 * <p>调研文档见仓库根目录 {@code docs/sdl3-research.md}。</p>
 */
package cn.pingyuanren.gdx.backends.sdl3;
