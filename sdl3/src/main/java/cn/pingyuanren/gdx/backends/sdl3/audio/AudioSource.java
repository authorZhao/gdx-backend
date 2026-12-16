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

import com.badlogic.gdx.files.FileHandle;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.function.Supplier;

/**
 * 一段音频数据从哪儿来（wav / mp3 / ogg，按内容认格式，不看扩展名）。
 *
 * <p>每调一次 {@link #open()} 给一条从头开始的新流，所以拿它做出来的 Music 能循环、能重新播放、能定位。</p>
 *
 * <p>几种建法：</p>
 * <ul>
 *   <li>{@link #of(FileHandle)}：每次重新读文件（libGDX 的 OpenAL 那条路就是这样）；</li>
 *   <li>{@link #inMemory(FileHandle)}：第一次用到时整份读进内存，以后都从内存开——播放、循环的时候不再碰磁盘。
 *       文件超过 {@link #MAX_BUFFERED} 字节的照旧每次读文件。{@link SdlAudio#newMusic(FileHandle)} 缺省用它；</li>
 *   <li>{@link #of(byte[])} / {@link #of(ByteBuffer)}：内存里的字节数据；</li>
 *   <li>{@link #of(InputStream)}：一条流。第一次打开时整份读进内存，所以只能建在"读得完"的流上；</li>
 *   <li>{@link #of(Supplier, String)}：每次调用给一条新流（网络、管道这类"从头来一遍"要重新取的源头）。</li>
 * </ul>
 */
public interface AudioSource {

    /** 整份读进内存的上限；再大的文件照旧每次读文件 */
    long MAX_BUFFERED = 64L << 20;

    /** 从头打开一条新的流。 */
    InputStream open() throws Exception;

    /** 名字（报错信息里用）。 */
    String name();

    /** 数据总字节数；不知道返回 -1。 */
    default long length() {
        return -1;
    }

    /** 每次打开都重新读文件。 */
    static AudioSource of(FileHandle file) {
        return new AudioSources.FileSource(file, false);
    }

    /** 第一次用到时整份读进内存，以后从内存开。 */
    static AudioSource inMemory(FileHandle file) {
        return new AudioSources.FileSource(file, true);
    }

    /** 内存里的一份 wav / mp3 / ogg。 */
    static AudioSource of(byte[] data) {
        return new AudioSources.BytesSource("音频数据", data);
    }

    /** 内存里的一份 wav / mp3 / ogg（带个名字，报错的时候看得出是哪一份）。 */
    static AudioSource of(String name, byte[] data) {
        return new AudioSources.BytesSource(name, data);
    }

    /** 内存里的一份 wav / mp3 / ogg；只取 position 到 limit 之间的，拷一份留下来（原缓冲可以随便动）。 */
    static AudioSource of(ByteBuffer data) {
        ByteBuffer slice = data.slice();
        byte[] bytes = new byte[slice.remaining()];
        slice.get(bytes);
        return new AudioSources.BytesSource("音频数据", bytes);
    }

    /** 一条流：第一次打开时整份读进内存，之后和字节数组一样可以反复播放。 */
    static AudioSource of(InputStream stream) {
        return new AudioSources.StreamSource(stream);
    }

    /** 每次打开都调一次 opener，拿一条新的流（不占内存；每次播放、循环、定位都重新读源头）。 */
    static AudioSource of(Supplier<? extends InputStream> opener, String name) {
        return new AudioSources.SupplierSource(opener, name);
    }
}
