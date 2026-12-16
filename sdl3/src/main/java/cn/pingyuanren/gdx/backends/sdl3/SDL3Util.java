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

import org.lwjgl.sdl.SDLError;

/** SDL3 后端内部小工具。 */
final class SDL3Util {

    private SDL3Util() {
    }

    /** 取最近一次 SDL 错误信息（取后清除）。 */
    static String getLastError() {
        String message = SDLError.SDL_GetError();
        SDLError.SDL_ClearError();
        return message == null ? "<null>" : message;
    }
}
