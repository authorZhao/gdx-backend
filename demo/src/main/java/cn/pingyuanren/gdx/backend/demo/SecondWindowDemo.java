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

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.glutils.ShapeRenderer;

/** 第二窗口内容：跟随时间的旋转方块 + ESC 关闭本窗口。 */
public class SecondWindowDemo extends ApplicationAdapter {

    private ShapeRenderer shapes;
    private OrthographicCamera camera;
    private float elapsed;

    @Override
    public void create() {
        shapes = new ShapeRenderer();
        camera = new OrthographicCamera();
        Gdx.app.log("Second", "second window created, GL=" + Gdx.graphics.getGLVersion().getVersionString());
    }

    @Override
    public void resize(int width, int height) {
        camera.setToOrtho(true, width, height);
        camera.update();
        Gdx.gl20.glViewport(0, 0, width, height);
    }

    @Override
    public void render() {
        elapsed += Gdx.graphics.getDeltaTime();
        GL20 gl = Gdx.gl20;
        gl.glClearColor(0.14f, 0.10f, 0.18f, 1f);
        gl.glClear(GL20.GL_COLOR_BUFFER_BIT);

        float cx = Gdx.graphics.getWidth() / 2f;
        float cy = Gdx.graphics.getHeight() / 2f;
        float size = 80 + 20 * (float) Math.sin(elapsed * 2f);

        shapes.setProjectionMatrix(camera.combined);
        shapes.begin(ShapeRenderer.ShapeType.Line);
        shapes.setColor(0.9f, 0.7f, 1f, 1f);
        // 旋转方块
        float a = elapsed;
        float s = size / 2;
        float[] xs = {(float) Math.cos(a) * s, (float) Math.cos(a + 1.57f) * s,
                (float) Math.cos(a + 3.14f) * s, (float) Math.cos(a + 4.71f) * s};
        float[] ys = {(float) Math.sin(a) * s, (float) Math.sin(a + 1.57f) * s,
                (float) Math.sin(a + 3.14f) * s, (float) Math.sin(a + 4.71f) * s};
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            shapes.line(cx + xs[i], cy + ys[i], cx + xs[j], cy + ys[j]);
        }
        shapes.end();

        if (Gdx.input.isKeyJustPressed(com.badlogic.gdx.Input.Keys.ESCAPE)) {
            // 只关第二个窗口：经由本窗口 listener 无法直接拿到 SDL3Window，
            // 用 postRunnable 查找非主窗口关闭
            Gdx.app.postRunnable(() -> {
                for (var w : ((cn.pingyuanren.gdx.backends.sdl3.SDL3Application) Gdx.app).getWindows()) {
                    if (w.getWindowID() != mainWindowId()) {
                        w.closeWindow();
                        return;
                    }
                }
            });
        }
    }

    private int mainWindowId() {
        var windows = ((cn.pingyuanren.gdx.backends.sdl3.SDL3Application) Gdx.app).getWindows();
        return windows.size > 0 ? windows.first().getWindowID() : -1;
    }

    @Override
    public void dispose() {
        shapes.dispose();
        Gdx.app.log("Second", "second window disposed");
    }
}
