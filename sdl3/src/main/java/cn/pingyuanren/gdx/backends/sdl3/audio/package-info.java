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

/**
 * 走 SDL 的音频（{@link cn.pingyuanren.gdx.backends.sdl3.audio.AudioApi#SDL}，0.2.11 起）：不开 OpenAL。
 *
 * <p>分三层：</p>
 * <ul>
 *   <li><b>数据从哪儿来</b>：{@link cn.pingyuanren.gdx.backends.sdl3.audio.AudioSource}（文件、字节数组、流）；
 *       {@link cn.pingyuanren.gdx.backends.sdl3.audio.AudioCodec} / {@link cn.pingyuanren.gdx.backends.sdl3.audio.PcmDecoder}
 *       把 wav / mp3 / ogg 解成 PCM（这一层 OpenAL 那条路也用）；</li>
 *   <li><b>放</b>：{@link cn.pingyuanren.gdx.backends.sdl3.audio.SdlAudioDevice}、
 *       {@link cn.pingyuanren.gdx.backends.sdl3.audio.SdlMusic} 各是一条 SDL 音频流，
 *       {@link cn.pingyuanren.gdx.backends.sdl3.audio.SdlSound} 们由一个 Java 混音台合成一条；</li>
 *   <li><b>输出</b>：一个 SDL 逻辑设备，所有流挂在它上面，由 SDL 混音、换成设备的格式。</li>
 * </ul>
 *
 * <p>入口是 {@link cn.pingyuanren.gdx.backends.sdl3.audio.SdlAudio}（{@code Gdx.audio} 在这条路上的类型）。
 * 约定：这个包里不往上用 FFM 回调（SDL 的音频线程不进 Java），只用下调——拿 native-image 打包的时候
 * 元数据里只需要登记下调的签名。</p>
 */
package cn.pingyuanren.gdx.backends.sdl3.audio;
