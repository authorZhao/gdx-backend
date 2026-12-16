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

import com.badlogic.gdx.ApplicationListener;

/**
 * 窗口事件回调（对齐官方 {@code Lwjgl3WindowListener}，Apache 2.0, See AUTHORS）。
 * 通过 {@link SDL3WindowConfiguration} 设置；close 事件可返回 false 取消。
 */
public interface SDL3WindowListener {

    /**
     * SDL 窗口创建完成后回调。此前调用任何涉及 SDL 函数的 {@link SDL3Window} 方法都不安全。
     * 主窗口是 {@link SDL3Application} 构造中的同步回调。
     */
    void created(SDL3Window window);

    /**
     * 窗口最小化/恢复。最小化时（若 {@code pauseWhenMinimized}）其
     * {@link ApplicationListener} 会被 pause，恢复时 resume。
     */
    void iconified(boolean isIconified);

    /** 窗口最大化/恢复。 */
    void maximized(boolean isMaximized);

    /** 窗口失去焦点（{@link ApplicationListener} 仍会被继续调用）。 */
    void focusLost();

    /** 窗口获得焦点。 */
    void focusGained();

    /** 用户请求关闭窗口（点关闭按钮等）。
     *
     * @return 是否真的关闭 */
    boolean closeRequested();

    /** 外部文件拖放进窗口。
     *
     * @param files 文件绝对路径数组 */
    void filesDropped(String[] files);

    /** 窗口内容损坏需要重绘（SDL_EXPOSED）。触发时自动 requestRendering。 */
    void refreshRequested();
}
