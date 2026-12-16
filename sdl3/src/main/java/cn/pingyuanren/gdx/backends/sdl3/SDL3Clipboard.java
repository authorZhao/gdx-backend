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

import com.badlogic.gdx.utils.Clipboard;
import org.lwjgl.sdl.SDLClipboard;

import java.nio.ByteBuffer;

import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.system.MemoryUtil.memUTF8;
import static org.lwjgl.sdl.SDLStdinc.nSDL_free;

/** {@link Clipboard} 的 SDL3 实现。 */
public class SDL3Clipboard implements Clipboard {

    @Override
    public boolean hasContents() {
        return SDLClipboard.SDL_HasClipboardText();
    }

    @Override
    public String getContents() {
        // SDL_GetClipboardText 返回的 char* 由调用方负责 SDL_free；
        // 这里用 n 版拿指针，复制为 Java String 后立即释放原生内存
        long ptr = SDLClipboard.nSDL_GetClipboardText();
        if (ptr == 0) return "";
        try {
            String text = memUTF8(ptr);
            return text == null ? "" : text;
        } finally {
            nSDL_free(ptr);
        }
    }

    @Override
    public void setContents(String content) {
        if (content == null) content = "";
        // 别走 SDL_SetClipboardText(CharSequence)：LWJGL 3.4 的那个重载把 UTF-8 编在它自己的线程栈上
        // （MemoryStack，默认 64 KB），字一多就 OutOfMemoryError("Out of stack space")——复制一篇长文章是悄悄失败的
        // （gdx-md 2026-12-06 报的，25 万字符）。这里编在栈外，调完就放：SDL_SetClipboardText 里面自己留一份。
        ByteBuffer utf8 = memUTF8(content, true);
        try {
            if (!SDLClipboard.SDL_SetClipboardText(utf8)) {
                throw new IllegalStateException("SDL_SetClipboardText failed: " + SDL3Util.getLastError());
            }
        } finally {
            memFree(utf8);
        }
    }
}
