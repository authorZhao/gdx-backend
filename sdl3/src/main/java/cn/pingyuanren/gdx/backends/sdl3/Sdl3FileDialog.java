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

import org.lwjgl.sdl.SDLDialog;
import org.lwjgl.sdl.SDL_DialogFileCallback;
import org.lwjgl.sdl.SDL_DialogFileFilter;
import org.lwjgl.sdl.SDL_Event;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.lwjgl.system.MemoryUtil.memUTF8;

/**
 * SDL3 原生文件对话框（SDL 3.2+）的同步封装：open / save / 选目录。
 *
 * <p>SDL 的对话框是异步回调（SDL 内部线程派发）；这里用 {@link CountDownLatch}
 * 转成阻塞语义（与 NFD 模态一致）。回调里只收集数据不做任何 SDL 调用。
 * filters 与 callback 的原生内存均在回调触发后才释放（SDL 对 filter 的持有
 * 语义未承诺调用返回即拷贝完成）。替代 lwjgl-nfd 依赖。</p>
 */
public final class Sdl3FileDialog {

    /**
     * 文件过滤器。注意 SDL 3.4 对 pattern 校验严格：只允许 [a-zA-Z0-9_.-] 与单个 {@code *}，
     * <b>不支持分号多通配</b>——多扩展请传多个 Filter 条目（对话框中显示为多个可选过滤器）。
     */
    public record Filter(String name, String pattern) {
    }

    private Sdl3FileDialog() {
    }

    /** 打开文件选择（单选）。extensions 如 "class","jar" 自动转 {@code *.ext} 过滤器。
     *
     * @return 选中的路径；取消返回 null */
    public static String openFile(long windowHandle, String... extensions) {
        List<String> result = openFiles(windowHandle, false, toFilters(extensions));
        return result.isEmpty() ? null : result.get(0);
    }

    /** 打开文件选择（可多选）。 */
    public static List<String> openFiles(long windowHandle, boolean allowMany, Filter... filters) {
        return show(windowHandle, Kind.OPEN, false, null, allowMany, filters);
    }

    /** 保存文件选择。
     *
     * @return 选中的路径（含默认名）；取消返回 null */
    public static String saveFile(long windowHandle, String defaultName, Filter... filters) {
        List<String> result = show(windowHandle, Kind.SAVE, false, defaultName, false, filters);
        return result.isEmpty() ? null : result.get(0);
    }

    /** 选择目录。
     *
     * @return 目录路径；取消返回 null */
    public static String pickFolder(long windowHandle) {
        List<String> result = show(windowHandle, Kind.FOLDER, false, null, false, new Filter[0]);
        return result.isEmpty() ? null : result.get(0);
    }

    // ------------------------------------------------------------------

    private enum Kind {OPEN, SAVE, FOLDER}

    private static List<String> show(long windowHandle, Kind kind, boolean allowManyUnused,
                                     String defaultName, boolean allowMany, Filter... filters) {
        List<String> result = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        // 堆分配（存活到回调后释放；filter 内嵌字符串单独分配）
        SDL_DialogFileFilter.Buffer filterBuffer = allocFilters(filters);
        SDL_DialogFileCallback callback = SDL_DialogFileCallback.create((userdata, filelist, filter) -> {
            try {
                if (filelist == 0) {
                    System.err.println("[Sdl3FileDialog] canceled/failed (filter=" + filter
                            + ", err=" + org.lwjgl.sdl.SDLError.SDL_GetError() + ")");
                }
                collect(filelist, result);
            } finally {
                // 回调触发即对话框生命周期结束：此刻释放 filter 与 upcall 安全
                freeFilters(filterBuffer);
                done.countDown();
            }
        });
        switch (kind) {
            case OPEN -> SDLDialog.SDL_ShowOpenFileDialog(callback, 0L, windowHandle, filterBuffer,
                    (CharSequence) null, allowMany);
            case SAVE -> SDLDialog.SDL_ShowSaveFileDialog(callback, 0L, windowHandle, filterBuffer,
                    defaultName == null ? null : (CharSequence) defaultName);
            case FOLDER -> SDLDialog.SDL_ShowOpenFolderDialog(callback, 0L, windowHandle,
                    (CharSequence) null, false);
        }
        try {
            if (org.lwjgl.sdl.SDLInit.SDL_IsMainThread()) {
                // 渲染/主线程等待：必须持续泵消息——模态对话框与父窗口间有跨线程
                // SendMessage，父窗口线程不泵会死锁（Win32 经典模态死锁）。
                // 模态期间泵出的事件丢弃（父窗口已 disable，事件本就无效）。
                java.nio.ByteBuffer evBuffer = org.lwjgl.system.MemoryUtil.memAlloc(
                        SDL_Event.SIZEOF + 128); // 同主循环 event：+128 防御余量（实测绑定 SIZEOF=128=DLL 写入量）
                SDL_Event ev = SDL_Event.create(org.lwjgl.system.MemoryUtil.memAddress(evBuffer));
                try {
                    while (done.getCount() > 0) {
                        org.lwjgl.sdl.SDLEvents.SDL_PumpEvents();
                        while (org.lwjgl.sdl.SDLEvents.SDL_PollEvent(ev)) {
                            // 丢弃模态期间事件
                        }
                        done.await(10, java.util.concurrent.TimeUnit.MILLISECONDS);
                    }
                } finally {
                    org.lwjgl.system.MemoryUtil.memFree(evBuffer);
                }
            } else {
                // 后台线程调用：主线程（调用方自己保证）继续泵，纯等待即可
                done.await();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            callback.free();
        }
        return result;
    }

    /** 回调数据收集：filelist 为以 NULL 结尾的 const char**（NULL 表示取消）。 */
    private static void collect(long filelist, List<String> out) {
        if (filelist == 0) return; // 用户取消
        int i = 0;
        for (; ; i++) {
            long ptr = org.lwjgl.system.MemoryUtil.memGetAddress(filelist + (long) i * 8);
            if (ptr == 0) break;
            String path = memUTF8(ptr);
            if (path != null && !path.isEmpty()) out.add(path);
        }
    }

    private static Filter[] toFilters(String[] extensions) {
        if (extensions == null || extensions.length == 0) return new Filter[0];
        // SDL 3.4 校验：pattern 只许 [a-zA-Z0-9_.-] 或单个 "*"（"*.png" 都不行）——用纯扩展名
        List<Filter> filters = new ArrayList<>();
        for (String ext : extensions) {
            filters.add(new Filter(ext.toUpperCase() + " 文件", ext));
        }
        return filters.toArray(new Filter[0]);
    }

    /** 堆分配 filters（name/pattern 的字符串单独分配，回调前保持存活）。 */
    private static SDL_DialogFileFilter.Buffer allocFilters(Filter... filters) {
        if (filters == null || filters.length == 0) return null;
        SDL_DialogFileFilter.Buffer buffer = SDL_DialogFileFilter.calloc(filters.length);
        for (int i = 0; i < filters.length; i++) {
            SDL_DialogFileFilter f = buffer.get(i);
            f.name(memUTF8(filters[i].name()));
            f.pattern(memUTF8(filters[i].pattern()));
        }
        return buffer;
    }

    /** 释放 filters 及其内嵌字符串。 */
    private static void freeFilters(SDL_DialogFileFilter.Buffer buffer) {
        if (buffer == null) return;
        for (int i = 0; i < buffer.remaining(); i++) {
            SDL_DialogFileFilter f = buffer.get(i);
            ByteBuffer name = f.name();
            ByteBuffer pattern = f.pattern();
            if (name != null) org.lwjgl.system.MemoryUtil.memFree(name);
            if (pattern != null) org.lwjgl.system.MemoryUtil.memFree(pattern);
        }
        buffer.free();
    }
}
