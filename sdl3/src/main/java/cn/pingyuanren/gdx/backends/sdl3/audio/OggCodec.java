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

import com.badlogic.gdx.utils.GdxRuntimeException;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/**
 * Ogg Vorbis：stb_vorbis（和 OpenAL 那条路给音效解码用的是同一个）。
 *
 * <p>整份编码数据要先读进原生内存，换来的是解码快、能直接定位、知道总长。原来那条路用的 JOrbis 是纯 Java 的流式解码，
 * 每开一路要占 2 MB 直接内存、还不能定位，这儿不用它。</p>
 */
public final class OggCodec implements AudioCodec {

    @Override
    public boolean detect(byte[] head, int length, String hint) {
        if (length >= 4 && WavCodec.ascii(head, 0, "OggS")) return true;
        return "ogg".equals(hint);
    }

    @Override
    public PcmDecoder open(AudioSource source) throws Exception {
        return new Decoder(source);
    }

    private static final class Decoder implements PcmDecoder {
        private final PcmFormat format;
        private final long handle;
        /** 整份编码数据（原生内存；解码器一直要用到关闭） */
        private final ByteBuffer encoded;
        /** 解出来的采样的中转（原生内存） */
        private final ShortBuffer samples;
        private long position;
        private boolean ended;

        Decoder(AudioSource source) throws Exception {
            byte[] data = AudioSources.readAll(source);
            if (data.length == 0) throw new GdxRuntimeException("Ogg 是空的：" + source.name());
            ByteBuffer buffer = MemoryUtil.memAlloc(data.length);
            long vorbis = 0;
            PcmFormat found;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                buffer.put(data);
                buffer.flip();
                IntBuffer error = stack.mallocInt(1);
                vorbis = STBVorbis.stb_vorbis_open_memory(buffer, error, null);
                if (vorbis == 0) {
                    throw new GdxRuntimeException("Ogg 打不开（stb_vorbis 错误码 " + error.get(0) + "）：" + source.name());
                }
                STBVorbisInfo info = STBVorbisInfo.malloc(stack);
                STBVorbis.stb_vorbis_get_info(vorbis, info);
                found = new PcmFormat(info.channels(), info.sample_rate(), false);
            } catch (Throwable t) {
                if (vorbis != 0) STBVorbis.stb_vorbis_close(vorbis);
                MemoryUtil.memFree(buffer);
                if (t instanceof IllegalArgumentException) {
                    throw new GdxRuntimeException("Ogg 放不了（" + source.name() + "）：" + t.getMessage(), t);
                }
                throw t;
            }
            format = found;
            handle = vorbis;
            encoded = buffer;
            // stb_vorbis 一回最多给 1 152 帧
            samples = MemoryUtil.memAllocShort(1152 * format.channels);
        }

        @Override
        public PcmFormat format() {
            return format;
        }

        @Override
        public int read(byte[] buf, int off, int len) {
            if (ended) return -1;
            int channels = format.channels;
            int frameSize = channels * 2;
            int wanted = Math.min(len / frameSize, samples.capacity() / channels);
            if (wanted <= 0) return 0;
            samples.position(0);
            samples.limit(wanted * channels);
            int frames = STBVorbis.stb_vorbis_get_samples_short_interleaved(handle, channels, samples);
            if (frames <= 0) {
                ended = true;
                return -1;
            }
            samples.limit(frames * channels);
            samples.position(0);
            int p = off;
            while (samples.hasRemaining()) {
                short sample = samples.get();
                buf[p++] = (byte) sample;
                buf[p++] = (byte) (sample >> 8);
            }
            position += frames;
            return frames * frameSize;
        }

        @Override
        public void reset() {
            seek(0);
        }

        @Override
        public boolean seek(float seconds) {
            long sample = (long) (seconds * format.sampleRate);
            if (sample > Integer.MAX_VALUE) return false;
            if (!STBVorbis.stb_vorbis_seek(handle, (int) sample)) return false;
            position = sample;
            ended = false;
            return true;
        }

        /** 总帧数；流里没写就是 -1 */
        long lengthInSamples() {
            return STBVorbis.stb_vorbis_stream_length_in_samples(handle);
        }

        @Override
        public void close() {
            STBVorbis.stb_vorbis_close(handle);
            MemoryUtil.memFree(samples);
            MemoryUtil.memFree(encoded);
        }
    }
}
