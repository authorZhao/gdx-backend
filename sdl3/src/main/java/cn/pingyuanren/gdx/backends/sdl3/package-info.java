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

/**
 * libgdx 桌面后端：基于 SDL3（替代 GLFW）的窗口、事件与输入实现。
 *
 * <p>底层绑定使用 LWJGL 3.4+ 的 {@code org.lwjgl:lwjgl-sdl} 模块（{@code org.lwjgl.sdl} 包），
 * 渲染走 LWJGL OpenGL 绑定。</p>
 *
 * <p>音频有两条路，由 {@code SDL3ApplicationConfiguration.setAudioApi} 选（缺省 OpenAL，和以前一样）：
 * OpenAL 是从官方后端原样拷来的那套（{@code com.badlogic.gdx.backends.lwjgl3.audio} 包里标着 COPIED VERBATIM 的类）；
 * {@link cn.pingyuanren.gdx.backends.sdl3.audio.AudioApi#SDL} 不开 OpenAL，走 SDL3 自己的音频设备
 * （{@code cn.pingyuanren.gdx.backends.sdl3.audio} 包，0.2.11 起）。</p>
 *
 * <p>调研文档见仓库根目录 {@code docs/sdl3-research.md}。</p>
 */
package cn.pingyuanren.gdx.backends.sdl3;
