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

import com.badlogic.gdx.graphics.Cursor;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.utils.GdxRuntimeException;
import org.lwjgl.sdl.SDL_Surface;
import org.lwjgl.sdl.SDLPixels;
import org.lwjgl.sdl.SDLSurface;
import org.lwjgl.sdl.SDLMouse;

import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_CROSSHAIR;
import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_DEFAULT;
import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_EW_RESIZE;
import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_MOVE;
import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_NESW_RESIZE;
import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_NOT_ALLOWED;
import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_NS_RESIZE;
import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_NWSE_RESIZE;
import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_POINTER;
import static org.lwjgl.sdl.SDLMouse.SDL_SYSTEM_CURSOR_TEXT;

/**
 * {@link Cursor} 的 SDL3 实现，结构对齐官方 Lwjgl3Cursor（Apache 2.0, See AUTHORS）：
 * 系统光标按 {@link SystemCursor} 缓存；自定义光标由 RGBA8888 {@link Pixmap} 创建。
 *
 * <p>已知限制：SDL 3.4.1 的 LWJGL 绑定未暴露 {@code SDL_SetCursorVisible}，
 * {@link SystemCursor#None} 用 1x1 全透明光标模拟隐藏。</p>
 */
public class SDL3Cursor implements Cursor {

    private static final Map<SystemCursor, SDL3Cursor> systemCursors = new HashMap<>();

    /** None 模式下隐藏过光标时为 true，切换回其他光标时恢复显示 */
    private static boolean hiddenByNoneCursor = false;

    final long sdlCursor;

    private SDL3Cursor(long sdlCursor) {
        this.sdlCursor = sdlCursor;
    }

    /** 隐藏系统光标（SDL3 真实 API，替代早期版本的透明光标模拟）。 */
    public static void hideCursor() {
        if (!SDLMouse.SDL_HideCursor()) {
            throw new GdxRuntimeException("SDL_HideCursor failed: " + SDL3Util.getLastError());
        }
        hiddenByNoneCursor = true;
    }

    /** 显示系统光标。 */
    public static void showCursor() {
        if (!SDLMouse.SDL_ShowCursor()) {
            throw new GdxRuntimeException("SDL_ShowCursor failed: " + SDL3Util.getLastError());
        }
        hiddenByNoneCursor = false;
    }

    /** @return 光标当前是否可见 */
    public static boolean isCursorVisible() {
        return SDLMouse.SDL_CursorVisible();
    }

    /** 创建/复用系统光标并应用到当前窗口（SDL_SetCursor 是进程级）。 */
    static SDL3Cursor setSystemCursor(SystemCursor systemCursor) {
        if (systemCursor == SystemCursor.None) {
            hideCursor();
            return null;
        }
        if (hiddenByNoneCursor) {
            // 离开 None 状态：恢复光标显示（对齐官方 inputModeBeforeNoneCursor 语义）
            showCursor();
        }
        SDL3Cursor cursor = systemCursors.get(systemCursor);
        if (cursor == null) {
            long handle = SDLMouse.SDL_CreateSystemCursor(toSdlSystemCursor(systemCursor));
            if (handle == 0) {
                throw new GdxRuntimeException("SDL_CreateSystemCursor failed: " + SDL3Util.getLastError());
            }
            cursor = new SDL3Cursor(handle);
            systemCursors.put(systemCursor, cursor);
        }
        cursor.set();
        return cursor;
    }

    private static int toSdlSystemCursor(SystemCursor systemCursor) {
        switch (systemCursor) {
            case Arrow:
                return SDL_SYSTEM_CURSOR_DEFAULT;
            case Ibeam:
                return SDL_SYSTEM_CURSOR_TEXT;
            case Crosshair:
                return SDL_SYSTEM_CURSOR_CROSSHAIR;
            case Hand:
                return SDL_SYSTEM_CURSOR_POINTER;
            case HorizontalResize:
                return SDL_SYSTEM_CURSOR_EW_RESIZE;
            case VerticalResize:
                return SDL_SYSTEM_CURSOR_NS_RESIZE;
            case NWSEResize:
                return SDL_SYSTEM_CURSOR_NWSE_RESIZE;
            case NESWResize:
                return SDL_SYSTEM_CURSOR_NESW_RESIZE;
            case AllResize:
                return SDL_SYSTEM_CURSOR_MOVE;
            case NotAllowed:
                return SDL_SYSTEM_CURSOR_NOT_ALLOWED;
            default:
                return SDL_SYSTEM_CURSOR_DEFAULT;
        }
    }

    /** 自定义像素光标（对齐官方：拷贝 pixmap 后直通像素给 SDL_Surface）。 */
    static SDL3Cursor pixmapCursor(Pixmap pixmap, int xHotspot, int yHotspot) {
        if (pixmap.getFormat() != Pixmap.Format.RGBA8888) {
            throw new GdxRuntimeException("Cursor image pixmap is not in RGBA8888 format.");
        }
        if (xHotspot < 0 || xHotspot >= pixmap.getWidth() || yHotspot < 0 || yHotspot >= pixmap.getHeight()) {
            throw new GdxRuntimeException(
                    "Cursor hotspot [" + xHotspot + ", " + yHotspot + "] not within image bounds ["
                            + pixmap.getWidth() + " x " + pixmap.getHeight() + "].");
        }
        Pixmap copy = new Pixmap(pixmap.getWidth(), pixmap.getHeight(), Pixmap.Format.RGBA8888);
        copy.setBlending(Pixmap.Blending.None);
        copy.drawPixmap(pixmap, 0, 0);
        try {
            SDL_Surface surface = SDLSurface.SDL_CreateSurfaceFrom(copy.getWidth(), copy.getHeight(),
                    SDLPixels.SDL_PIXELFORMAT_RGBA32, copy.getPixels(), copy.getWidth() * 4);
            if (surface == null) {
                throw new GdxRuntimeException("SDL_CreateSurfaceFrom failed: " + SDL3Util.getLastError());
            }
            long handle = SDLMouse.SDL_CreateColorCursor(surface, xHotspot, yHotspot);
            SDLSurface.SDL_DestroySurface(surface);
            if (handle == 0) {
                throw new GdxRuntimeException("SDL_CreateColorCursor failed: " + SDL3Util.getLastError());
            }
            return new SDL3Cursor(handle);
        } finally {
            copy.dispose();
        }
    }

    void set() {
        SDLMouse.SDL_SetCursor(sdlCursor);
    }

    @Override
    public void dispose() {
        SDLMouse.SDL_DestroyCursor(sdlCursor);
        systemCursors.values().removeIf(c -> c == this);
    }
}
