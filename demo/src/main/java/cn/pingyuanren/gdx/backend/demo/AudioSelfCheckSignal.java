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

package cn.pingyuanren.gdx.backend.demo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 音频自检的最后一段：读 SDL 的 disk 驱动写出来的文件（本来该送到喇叭的采样：32 位浮点、立体声、交错的），
 * 一段一段地对。前一段一段放过去的声音之间都隔了大半秒静音，所以按静音切开就是按顺序排好的那些段；
 * 第一段是个"记号"（左 0.9、右 -0.9），前面的都不看。
 */
final class AudioSelfCheckSignal {
    /** 输出设备的采样率（自检在主循环里记下来） */
    static volatile int outputRate;

    private AudioSelfCheckSignal() {
    }

    static void analyze(String file, int rate, List<AudioSelfCheck.Expect> expects, AudioSelfCheck.Check check) {
        try {
            byte[] raw = Files.readAllBytes(Path.of(file));
            int frames = raw.length / 8;
            float[] left = new float[frames], right = new float[frames];
            ByteBuffer buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < frames; i++) {
                left[i] = buffer.getFloat();
                right[i] = buffer.getFloat();
            }
            check.ok("disk 驱动：文件读到了", frames > 0 && rate > 0,
                    raw.length + " 字节 = " + frames + " 帧 = " + (frames / (float) rate) + " 秒（" + rate + " Hz）");
            if (frames == 0 || rate <= 0) return;

            // 切段：连续不到 40 帧的静音不打断
            List<int[]> segments = new ArrayList<>();
            int start = -1, quiet = 0;
            for (int i = 0; i < frames; i++) {
                boolean loud = Math.abs(left[i]) > 0.002f || Math.abs(right[i]) > 0.002f;
                if (loud) {
                    if (start < 0) start = i;
                    quiet = 0;
                } else if (start >= 0 && ++quiet >= 40) {
                    segments.add(new int[] {start, i - quiet});
                    start = -1;
                }
            }
            if (start >= 0) segments.add(new int[] {start, frames});
            segments.removeIf(segment -> segment[1] - segment[0] < 40);

            int mark = -1;
            for (int i = 0; i < segments.size() && mark < 0; i++) {
                float[] mean = mean(left, right, segments.get(i));
                if (AudioSelfCheckCodecs.near(mean[0], 0.9f, 0.02f) && AudioSelfCheckCodecs.near(mean[1], -0.9f, 0.02f)) mark = i;
            }
            check.ok("disk 驱动：找到记号了", mark >= 0, "一共 " + segments.size() + " 段，记号是第 " + (mark + 1) + " 段");
            if (mark < 0) {
                for (int i = 0; i < Math.min(segments.size(), 30); i++) {
                    float[] mean = mean(left, right, segments.get(i));
                    System.out.println("    第 " + (i + 1) + " 段：" + (segments.get(i)[1] - segments.get(i)[0]) + " 帧，左 " + mean[0]
                            + "，右 " + mean[1] + "，从 " + (segments.get(i)[0] / (float) rate) + " 秒起");
                }
                return;
            }

            for (int k = 0; k < expects.size(); k++) {
                AudioSelfCheck.Expect expect = expects.get(k);
                int at = mark + k;
                if (at >= segments.size()) {
                    check.ok(expect.name, false, "从记号数起只有 " + (segments.size() - mark) + " 段，没找到第 " + (k + 1) + " 段");
                    continue;
                }
                int[] segment = segments.get(at);
                // 取中间的 60%：头尾有缓冲的边界和重采样的过渡
                int from = segment[0] + (segment[1] - segment[0]) * 2 / 10;
                int to = segment[0] + (segment[1] - segment[0]) * 8 / 10;
                float[] mean = mean(left, right, segment[0], segment[1]);
                float rmsLeft = rms(left, from, to), rmsRight = rms(right, from, to);
                String detail = (segment[1] - segment[0]) + " 帧，左 " + mean[0] + " / 右 " + mean[1]
                        + "，有效值 左 " + rmsLeft + " / 右 " + rmsRight;
                if (expect.audible) {
                    check.ok(expect.name, rmsLeft > 0.005f || rmsRight > 0.005f, detail);
                } else if (expect.hzLeft == 0) {
                    check.ok(expect.name, AudioSelfCheckCodecs.near(mean[0], expect.left, 0.01f)
                            && AudioSelfCheckCodecs.near(mean[1], expect.right, 0.01f), detail + "（期望 " + expect.left + " / " + expect.right + "）");
                } else {
                    boolean leftOk = tone(left, from, to, expect.hzLeft, rate);
                    boolean rightOk = tone(right, from, to, expect.hzRight, rate);
                    boolean levelOk = AudioSelfCheckCodecs.near(rmsLeft, expect.rmsLeft, expect.rmsLeft * 0.2f)
                            && AudioSelfCheckCodecs.near(rmsRight, expect.rmsRight, expect.rmsRight * 0.2f);
                    check.ok(expect.name, leftOk && rightOk && levelOk, detail
                            + "（期望 左 " + expect.hzLeft + " Hz、右 " + expect.hzRight + " Hz，有效值 " + expect.rmsLeft
                            + "；频率对：左 " + leftOk + " 右 " + rightOk + "，响度对：" + levelOk + "）");
                }
            }
        } catch (IOException e) {
            check.ok("disk 驱动：读输出文件", false, e.toString());
        }
    }

    private static float[] mean(float[] left, float[] right, int[] segment) {
        return mean(left, right, segment[0], segment[1]);
    }

    private static float[] mean(float[] left, float[] right, int from, int to) {
        float sumLeft = 0, sumRight = 0;
        for (int i = from; i < to; i++) {
            sumLeft += left[i];
            sumRight += right[i];
        }
        float count = Math.max(1, to - from);
        return new float[] {sumLeft / count, sumRight / count};
    }

    private static float rms(float[] samples, int from, int to) {
        double sum = 0;
        int count = 0;
        for (int i = from; i < to; i++) {
            sum += samples[i] * samples[i];
            count++;
        }
        return count == 0 ? 0 : (float) Math.sqrt(sum / count);
    }

    /** 这一段里 hz 这个频率是不是主角：它自己的功率要比两边（×0.7、×1.3）都大得多。 */
    private static boolean tone(float[] samples, int from, int to, float hz, int rate) {
        double at = power(samples, from, to, hz, rate);
        double below = power(samples, from, to, hz * 0.7f, rate);
        double above = power(samples, from, to, hz * 1.3f, rate);
        return at > 9 * Math.max(below, above);
    }

    private static double power(float[] samples, int from, int to, float hz, int rate) {
        double real = 0, imaginary = 0;
        for (int i = from; i < to; i++) {
            double angle = 2 * Math.PI * hz * (i - from) / rate;
            real += samples[i] * Math.cos(angle);
            imaginary -= samples[i] * Math.sin(angle);
        }
        return real * real + imaginary * imaginary;
    }
}
