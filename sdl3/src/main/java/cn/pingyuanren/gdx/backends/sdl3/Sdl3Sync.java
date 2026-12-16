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

/**
 * 帧率限制器（纯 Java，不依赖任何窗口库）。
 *
 * <p>移植自 libgdx lwjgl3 后端的 Sync（Apache 2.0，See AUTHORS），把其中的
 * GLFW 计时调用替换为 {@link System#nanoTime()}。</p>
 */
class Sdl3Sync {

    private long nextFrame = System.nanoTime();

    private boolean initialised;
    private long sleepGranularity = 1; // ms

    public void sync(int fps) {
        if (fps <= 0) return;
        if (!initialised) initialise();

        long now = System.nanoTime();
        long target = nextFrame;

        if (now > target) {
            // 已经落后一帧以上：以当前时间为基准重新排队，避免疯狂追赶
            nextFrame = now + 1_000_000_000L / fps;
            return;
        }

        try {
            // sleep 粒度修正循环（nanos → 毫秒粒度逼近目标时刻）
            while (now < target) {
                long remaining = target - now;
                long ms = remaining / 1_000_000L;
                if (ms > sleepGranularity) {
                    Thread.sleep(ms - sleepGranularity);
                } else if (ms > 0) {
                    Thread.sleep(0, (int) Math.min(remaining, 500_000));
                }
                now = System.nanoTime();
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }

        nextFrame = target + 1_000_000_000L / fps;
    }

    private void initialise() {
        initialised = true;
        // Windows 默认计时器粒度约 15.6ms；经验值 1ms 已能良好工作
        // （JDK 9+ 的 Thread.sleep 已使用高精度计时，无需再测粒度）
        sleepGranularity = 1;
    }
}
