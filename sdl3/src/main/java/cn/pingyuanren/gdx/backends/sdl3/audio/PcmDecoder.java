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

package cn.pingyuanren.gdx.backends.sdl3.audio;

import java.io.Closeable;
import java.io.IOException;

/**
 * 一路正在进行的"编码数据 → PCM"解码。
 *
 * <p>每调一次 {@link AudioCodec#open} 得到一个新的，从头开始。实现不要求线程安全：同一路解码一次只由一条线程用。</p>
 */
public interface PcmDecoder extends Closeable {

    /** 解出来的 PCM 长什么样。建好以后不变。 */
    PcmFormat format();

    /**
     * 解出 PCM 写到 {@code buf[off, off + len)}。
     *
     * @return 写进去的字节数（总是整帧）；到头了、什么都没写，返回 -1
     */
    int read(byte[] buf, int off, int len) throws IOException;

    /** 回到开头，接着解出来的又是第一帧。 */
    void reset() throws IOException;

    /**
     * 直接跳到第 seconds 秒。只有能不靠"解了再丢"跳过去的实现才管用（WAV、ogg 是这样，mp3 不是）。
     *
     * @return 做得到并且做了返回 true；做不到返回 false，调用方自己 {@link #reset()} 以后边解边丢
     */
    default boolean seek(float seconds) throws IOException {
        return false;
    }

    @Override
    void close();
}
