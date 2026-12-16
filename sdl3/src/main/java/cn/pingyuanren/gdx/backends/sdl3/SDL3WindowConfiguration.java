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

import com.badlogic.gdx.Files.FileType;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.glutils.HdpiMode;

/**
 * 窗口级配置（对齐官方 {@code Lwjgl3WindowConfiguration}，Apache 2.0, See AUTHORS）。
 * {@link SDL3ApplicationConfiguration} 继承本类；额外窗口用本类配置后经
 * {@link SDL3Application#newWindow} 创建。
 */
public class SDL3WindowConfiguration {

    int windowX = -1;
    int windowY = -1;
    int windowWidth = 640;
    int windowHeight = 480;
    int windowMinWidth = -1, windowMinHeight = -1, windowMaxWidth = -1, windowMaxHeight = -1;
    boolean windowResizable = true;
    boolean windowDecorated = true;
    boolean windowMaximized = false;
    SDL3Graphics.SDL3Monitor maximizedMonitor;
    FileType windowIconFileType;
    String[] windowIconPaths;
    SDL3WindowListener windowListener;
    SDL3Graphics.SDL3DisplayMode fullscreenMode;
    /** 直接以桌面当前模式全屏（fullscreenMode 为 null 时生效） */
    boolean fullscreenDesktop = false;
    String title;
    Color initialBackgroundColor = Color.BLACK;
    boolean initialVisible = true;
    boolean vSyncEnabled = true;
    HdpiMode hdpiMode = HdpiMode.Logical;

    void setWindowConfiguration(SDL3WindowConfiguration config) {
        windowX = config.windowX;
        windowY = config.windowY;
        windowWidth = config.windowWidth;
        windowHeight = config.windowHeight;
        windowMinWidth = config.windowMinWidth;
        windowMinHeight = config.windowMinHeight;
        windowMaxWidth = config.windowMaxWidth;
        windowMaxHeight = config.windowMaxHeight;
        windowResizable = config.windowResizable;
        windowDecorated = config.windowDecorated;
        windowMaximized = config.windowMaximized;
        maximizedMonitor = config.maximizedMonitor;
        autoIconify = config.autoIconify;
        windowIconFileType = config.windowIconFileType;
        if (config.windowIconPaths != null) {
            windowIconPaths = java.util.Arrays.copyOf(config.windowIconPaths, config.windowIconPaths.length);
        }
        windowListener = config.windowListener;
        fullscreenMode = config.fullscreenMode;
        fullscreenDesktop = config.fullscreenDesktop;
        title = config.title;
        initialBackgroundColor = config.initialBackgroundColor;
        initialVisible = config.initialVisible;
        vSyncEnabled = config.vSyncEnabled;
        hdpiMode = config.hdpiMode;
    }

    boolean autoIconify = true;

    /** @param visibility 创建时窗口是否可见（默认 true） */
    public void setInitialVisible(boolean visibility) {
        this.initialVisible = visibility;
    }

    /** 设置窗口模式尺寸（默认 640x480）。 */
    public void setWindowedMode(int width, int height) {
        this.windowWidth = width;
        this.windowHeight = height;
    }

    /** @param resizable 窗口是否可调整大小（默认 true） */
    public void setResizable(boolean resizable) {
        this.windowResizable = resizable;
    }

    /** @param decorated 是否显示标题栏边框（默认 true） */
    public void setDecorated(boolean decorated) {
        this.windowDecorated = decorated;
    }

    /** @param maximized 启动时是否最大化（全屏时忽略，默认 false） */
    public void setMaximized(boolean maximized) {
        this.windowMaximized = maximized;
    }

    /** 设置窗口最小/最大尺寸限制，-1 表示不限制。 */
    public void setSizeLimits(int minWidth, int minHeight, int maxWidth, int maxHeight) {
        this.windowMinWidth = minWidth;
        this.windowMinHeight = minHeight;
        this.windowMaxWidth = maxWidth;
        this.windowMaxHeight = maxHeight;
    }

    /** 设置窗口初始位置（逻辑坐标，跨显示器虚拟桌面）。 */
    public void setWindowPosition(int x, int y) {
        this.windowX = x;
        this.windowY = y;
    }

    /** 设置窗口标题。 */
    public void setTitle(String title) {
        this.title = title;
    }

    /** 启动时以指定显示器模式全屏。 */
    public void setFullscreenMode(SDL3Graphics.SDL3DisplayMode mode) {
        this.fullscreenMode = mode;
    }

    /** 启动时以桌面当前模式全屏（简化入口）。 */
    public void setFullscreenDesktop(boolean fullscreen) {
        this.fullscreenDesktop = fullscreen;
    }

    /** 设置窗口图标（RGBA8888 Pixmap 最佳；macOS 无效）。 */
    public void setWindowIcon(FileType fileType, String... filePaths) {
        this.windowIconFileType = fileType;
        this.windowIconPaths = filePaths;
    }

    /** 设置窗口事件监听器。 */
    public void setWindowListener(SDL3WindowListener listener) {
        this.windowListener = listener;
    }

    /** 设置初始背景色（窗口创建后首两帧清屏色，默认黑）。 */
    public void setInitialBackgroundColor(Color color) {
        this.initialBackgroundColor = color;
    }

    /** @param vsync 是否开启垂直同步（默认 true） */
    public void setVSyncEnabled(boolean vsync) {
        this.vSyncEnabled = vsync;
    }

    /** HiDPI 坐标模式（默认 {@link HdpiMode#Logical}）。 */
    public void useHdpiMode(HdpiMode mode) {
        this.hdpiMode = mode;
    }

    /** 全屏窗口失焦时是否自动最小化（模拟 GLFW_AUTO_ICONIFY，默认 true）。 */
    public void setAutoIconify(boolean autoIconify) {
        this.autoIconify = autoIconify;
    }
}
