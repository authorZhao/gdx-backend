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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.function.Supplier;

/** {@link AudioSource} 的几种实现，都在这儿（包内可见）。 */
final class AudioSources {

    private AudioSources() {
    }

    static byte[] readAll(AudioSource source) throws Exception {
        try (InputStream in = source.open()) {
            return readUpTo(in, Integer.MAX_VALUE - 8);
        }
    }

    /** 从流里读到头为止；超过 limit 字节抛 IOException。 */
    static byte[] readUpTo(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(8192, Math.min(limit, 1 << 20)));
        byte[] buf = new byte[64 << 10];
        while (true) {
            int n = in.read(buf);
            if (n < 0) break;
            if (out.size() > limit - n) throw new IOException("数据超过 " + limit + " 字节");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** 内存里现成的一份。 */
    static final class BytesSource implements AudioSource {
        private final String name;
        private final byte[] data;

        BytesSource(String name, byte[] data) {
            this.name = Objects.requireNonNull(name, "name");
            this.data = Objects.requireNonNull(data, "data");
        }

        @Override
        public InputStream open() {
            return new ByteArrayInputStream(data);
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public long length() {
            return data.length;
        }
    }

    /**
     * 文件。buffered = true 的时候第一次打开把整份读进内存留着，以后都从内存开。
     * 文件比 {@link AudioSource#MAX_BUFFERED} 大的不留（第一次读完发现了，或者长度一开始就知道）。
     */
    static final class FileSource implements AudioSource {
        private final FileHandle file;
        private boolean buffered;
        private byte[] data;

        FileSource(FileHandle file, boolean buffered) {
            this.file = file;
            long length = file.length();
            this.buffered = buffered && (length <= 0 || length <= AudioSource.MAX_BUFFERED);
        }

        @Override
        public InputStream open() {
            if (!buffered) return file.read();
            synchronized (this) {
                if (data == null) {
                    byte[] read;
                    try (InputStream in = file.read()) {
                        read = readUpTo(in, (int) AudioSource.MAX_BUFFERED + 1);
                    } catch (IOException e) {
                        throw new com.badlogic.gdx.utils.GdxRuntimeException("读不了音频文件：" + file, e);
                    }
                    if (read.length > AudioSource.MAX_BUFFERED) {
                        buffered = false;   // 太大了，不留
                        return file.read();
                    }
                    data = read;
                }
                return new ByteArrayInputStream(data);
            }
        }

        @Override
        public String name() {
            return file.path();
        }

        @Override
        public long length() {
            byte[] d = data;
            return d != null ? d.length : file.length();
        }
    }

    /** 一条流：第一次打开时整份读进内存，之后可以反复从头来。 */
    static final class StreamSource implements AudioSource {
        private final InputStream stream;
        private byte[] data;
        private boolean consumed;

        StreamSource(InputStream stream) {
            this.stream = Objects.requireNonNull(stream, "stream");
        }

        @Override
        public synchronized InputStream open() throws IOException {
            if (data == null) {
                if (consumed) throw new EOFException("这条流已经读过了，没法再从头来一遍");
                consumed = true;
                try {
                    data = readUpTo(stream, Integer.MAX_VALUE - 8);
                } finally {
                    stream.close();
                }
            }
            return new ByteArrayInputStream(data);
        }

        @Override
        public String name() {
            return "音频流";
        }

        @Override
        public synchronized long length() {
            return data == null ? -1 : data.length;
        }
    }

    /** 每次打开都问一遍 opener。 */
    static final class SupplierSource implements AudioSource {
        private final Supplier<? extends InputStream> opener;
        private final String name;

        SupplierSource(Supplier<? extends InputStream> opener, String name) {
            this.opener = Objects.requireNonNull(opener, "opener");
            this.name = name == null ? "音频流" : name;
        }

        @Override
        public InputStream open() throws Exception {
            InputStream in = opener.get();
            if (in == null) throw new EOFException(name + "：取不到新的流");
            return in;
        }

        @Override
        public String name() {
            return name;
        }
    }
}
