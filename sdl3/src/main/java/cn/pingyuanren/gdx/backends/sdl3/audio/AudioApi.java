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

/**
 * 声音走哪条路。
 *
 * <ul>
 *   <li>{@link #OPENAL}：老路。从官方 lwjgl3 后端原样拷来的 OpenAL 音频栈（OpenAL Soft），mp3 / ogg 的解码在渲染线程的
 *       {@code audio.update()} 里做，Music 播放的时候反复读文件。</li>
 *   <li>{@link #SDL}：不开 OpenAL。输出走 SDL3 的音频设备和音频流：重采样、格式转换、混音由 SDL 原生做，解码在各自的线程上；
 *       WAV 认得比老路多（24 / 32 位、A-law、mu-law、IMA ADPCM、MS ADPCM）。另外能直接吃字节数组和流，见 {@link SdlAudio}。</li>
 * </ul>
 *
 * <p>缺省走哪条由 {@code SDL3ApplicationConfiguration.setAudioApi} 定（系统属性 {@code sdl3.audio} 优先）。
 * 个别声音要单独指定，用 {@link SdlAudio} 里带 {@code AudioApi} 参数的 {@code newMusic / newSound / newAudioDevice}；
 * 另一条路在第一次用到的时候才起来。</p>
 */
public enum AudioApi {
    OPENAL, SDL
}
