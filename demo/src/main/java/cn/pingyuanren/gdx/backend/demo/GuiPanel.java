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

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.ui.CheckBox;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ProgressBar;
import com.badlogic.gdx.scenes.scene2d.ui.SelectBox;
import com.badlogic.gdx.scenes.scene2d.ui.Skin;
import com.badlogic.gdx.scenes.scene2d.ui.Slider;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextArea;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.ui.TextField;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.Align;
import cn.pingyuanren.gdx.backends.sdl3.SDL3Input;

/**
 * scene2d GUI 组件测试面板（程序化 Skin，无资产依赖）：
 * Label / TextButton / CheckBox / Slider / SelectBox / TextField(IME 候选窗跟随) /
 * TextArea / ProgressBar / Image(PNG+程序纹理) / DragAndDrop 拖拽。
 */
public class GuiPanel {

    private final Stage stage;
    private final BitmapFont font;
    private Label statusLabel;
    private TextField textField;
    private Texture checkerTexture;
    private Texture buttonTex1, buttonTex2, buttonTex3;

    public GuiPanel(BitmapFont font) {
        this.font = font;
        this.stage = new Stage();
        Skin skin = buildSkin(font);
        Table root = new Table(skin);
        root.setFillParent(true);
        root.left().top().pad(10);
        root.defaults().left().pad(4);
        stage.addActor(root);

        // --- 状态行 ---
        statusLabel = new Label("status: ready", skin);
        root.add(statusLabel).colspan(2).row();

        // --- TextButton（点击计数） ---
        TextButton button = new TextButton("Click me", skin);
        final int[] count = {0};
        button.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                count[0]++;
                statusLabel.setText("button clicked " + count[0] + "x");
            }
        });
        root.add("TextButton:").padTop(10);
        root.add(button).row();

        // --- CheckBox ---
        CheckBox checkBox = new CheckBox(" enabled", skin);
        checkBox.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                statusLabel.setText("checkbox = " + checkBox.isChecked());
            }
        });
        root.add("CheckBox:").padTop(10);
        root.add(checkBox).row();

        // --- Slider（值联动 Label） ---
        Label sliderValue = new Label("50", skin);
        Slider slider = new Slider(0, 100, 1, false, skin);
        slider.setValue(50);
        slider.addListener(event -> {
            sliderValue.setText(String.valueOf((int) slider.getValue()));
            return false;
        });
        root.add("Slider:").padTop(10);
        Table sliderBox = new Table(skin);
        sliderBox.add(slider).width(160);
        sliderBox.add(sliderValue).padLeft(8);
        root.add(sliderBox).row();

        // --- ProgressBar（随时间动画） ---
        ProgressBar progressBar = new ProgressBar(0, 100, 0.5f, false, skin);
        progressBar.setValue(30);
        root.add("ProgressBar:").padTop(10);
        root.add(progressBar).width(200).row();

        // --- SelectBox ---
        SelectBox<String> selectBox = new SelectBox<>(skin);
        selectBox.setItems("Item A", "Item B", "Item C");
        selectBox.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                statusLabel.setText("selected: " + selectBox.getSelected());
            }
        });
        root.add("SelectBox:").padTop(10);
        root.add(selectBox).row();

        // --- TextField（配合 IME：候选窗跟随输入框） ---
        textField = new TextField("", skin);
        textField.setMessageText("type here (try IME)");
        root.add("TextField:").padTop(10);
        root.add(textField).width(240).row();

        // --- TextArea ---
        TextArea textArea = new TextArea("", skin);
        textArea.setMessageText("multi-line\ninput");
        root.add("TextArea:").padTop(10);
        root.add(textArea).width(240).height(56).row();

        // --- 图片 + DragAndDrop 拖拽 ---
        Table dragRow = new Table(skin);
        dragRow.defaults().pad(4);
        // PNG 资源图片
        Image pngImage = new Image(new Texture(Gdx.files.internal("icon48.png")));
        pngImage.setSize(48, 48);
        // 程序生成棋盘纹理
        checkerTexture = createCheckerTexture(48, 6);
        Image checkerImage = new Image(new TextureRegion(checkerTexture));
        checkerImage.setSize(48, 48);
        // 拖放目标槽
        Image slot = new Image(((TextureRegionDrawable) skin.get("white", Drawable.class))
                .tint(new Color(0.25f, 0.28f, 0.33f, 1f)));
        slot.setSize(64, 64);
        Label dropLabel = new Label("drop here", skin);
        dropLabel.setColor(0.7f, 0.75f, 0.8f, 1f);

        com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop dnd = new com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop();
        dnd.addSource(new com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Source(pngImage) {
            @Override
            public com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Payload dragStart(
                    InputEvent event, float x, float y, int pointer) {
                statusLabel.setText("drag png icon ...");
                com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Payload payload =
                        new com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Payload();
                payload.setDragActor(new Image(new Texture(Gdx.files.internal("icon48.png"))));
                return payload;
            }
        });
        dnd.addSource(new com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Source(checkerImage) {
            @Override
            public com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Payload dragStart(
                    InputEvent event, float x, float y, int pointer) {
                statusLabel.setText("drag checker ...");
                com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Payload payload =
                        new com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Payload();
                payload.setDragActor(new Image(new TextureRegion(checkerTexture)));
                return payload;
            }
        });
        final int[] dropCount = {0};
        dnd.addTarget(new com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Target(slot) {
            @Override
            public boolean drag(com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Source source,
                                com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Payload payload, float x, float y, int pointer) {
                slot.setColor(0.35f, 0.55f, 0.4f, 1f);
                return true;
            }

            @Override
            public void drop(com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Source source,
                             com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Payload payload, float x, float y, int pointer) {
                slot.setColor(0.25f, 0.28f, 0.33f, 1f);
                dropCount[0]++;
                statusLabel.setText("dropped " + dropCount[0] + "x (drop target accepts)");
            }

            @Override
            public void reset(com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Source source,
                              com.badlogic.gdx.scenes.scene2d.utils.DragAndDrop.Payload payload) {
                slot.setColor(0.25f, 0.28f, 0.33f, 1f);
            }
        });

        dragRow.add(pngImage).size(48);
        dragRow.add(checkerImage).size(48).padLeft(8);
        dragRow.add(slot).size(64).padLeft(16);
        dragRow.add(dropLabel).padLeft(4).expandX().left();
        root.add("Drag&Drop:").padTop(10);
        root.add(dragRow).row();

        this.progressBarRef = progressBar;
    }

    private ProgressBar progressBarRef;

    /** 每帧驱动（act + draw 之外的状态推进）。 */
    public void update(float delta) {
        stage.act(delta);
        progressBarRef.setValue((progressBarRef.getValue() + delta * 20f) % 100f);
    }

    public void draw() {
        stage.draw();
        // IME 候选窗跟随：把输入区域对到获得键盘焦点的 TextField 上方
        Actor focus = stage.getKeyboardFocus();
        if (focus instanceof TextField tf && Gdx.input instanceof SDL3Input sdl3Input) {
            Vector2 v = tf.localToStageCoordinates(new Vector2(0, tf.getHeight()));
            stage.stageToScreenCoordinates(v);
            int x = (int) v.x;
            int y = Gdx.graphics.getHeight() - (int) v.y; // 屏幕 y-up → 窗口 y-down
            sdl3Input.setTextInputRectangle(x, y, (int) tf.getWidth(), (int) tf.getHeight());
        }
    }

    public Stage getStage() {
        return stage;
    }

    public void resize(int width, int height) {
        stage.getViewport().update(width, height, true);
    }

    public void dispose() {
        stage.dispose();
        if (checkerTexture != null) checkerTexture.dispose();
        if (buttonTex1 != null) buttonTex1.dispose();
        if (buttonTex2 != null) buttonTex2.dispose();
        if (buttonTex3 != null) buttonTex3.dispose();
    }

    // ------------------------------------------------------------------
    // 程序化 Skin（无资产依赖）
    // ------------------------------------------------------------------

    private Skin buildSkin(BitmapFont font) {
        Skin skin = new Skin();
        skin.add("default", font, BitmapFont.class);
        TextureRegionDrawable white = (TextureRegionDrawable) solidDrawable(0.16f, 0.19f, 0.24f, 1f);
        skin.add("white", white, TextureRegionDrawable.class);
        skin.add("white", white, Drawable.class);

        // Label
        skin.add("default", new Label.LabelStyle(font, new Color(0.92f, 0.95f, 1f, 1f)));

        // TextButton 三态
        buttonTex1 = solidTexture(new Color(0.20f, 0.26f, 0.36f, 1f));
        buttonTex2 = solidTexture(new Color(0.14f, 0.19f, 0.27f, 1f));
        buttonTex3 = solidTexture(new Color(0.27f, 0.35f, 0.48f, 1f));
        TextButton.TextButtonStyle buttonStyle = new TextButton.TextButtonStyle();
        buttonStyle.font = font;
        buttonStyle.fontColor = new Color(0.95f, 0.97f, 1f, 1f);
        buttonStyle.up = new TextureRegionDrawable(new TextureRegion(buttonTex1));
        buttonStyle.down = new TextureRegionDrawable(new TextureRegion(buttonTex2));
        buttonStyle.over = new TextureRegionDrawable(new TextureRegion(buttonTex3));
        skin.add("default", buttonStyle);

        // CheckBox
        TextureRegionDrawable boxOff = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.2f, 0.25f, 0.33f, 1f))));
        TextureRegionDrawable boxOn = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.30f, 0.55f, 0.40f, 1f))));
        CheckBox.CheckBoxStyle checkBoxStyle = new CheckBox.CheckBoxStyle();
        checkBoxStyle.font = font;
        checkBoxStyle.checkboxOff = boxOff;
        checkBoxStyle.checkboxOn = boxOn;
        skin.add("default", checkBoxStyle);

        // Slider
        Slider.SliderStyle sliderStyle = new Slider.SliderStyle();
        sliderStyle.background = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.18f, 0.22f, 0.29f, 1f))));
        sliderStyle.knob = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.55f, 0.65f, 0.85f, 1f))));
        sliderStyle.knob.setMinWidth(14);
        sliderStyle.knob.setMinHeight(20);
        sliderStyle.background.setMinHeight(6);
        skin.add("default-horizontal", sliderStyle);

        // ProgressBar
        ProgressBar.ProgressBarStyle progressStyle = new ProgressBar.ProgressBarStyle();
        progressStyle.background = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.18f, 0.22f, 0.29f, 1f))));
        progressStyle.knob = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.45f, 0.75f, 0.55f, 1f))));
        progressStyle.knob.setMinWidth(10);
        progressStyle.background.setMinHeight(8);
        skin.add("default-horizontal", progressStyle);

        // SelectBox
        SelectBox.SelectBoxStyle selectStyle = new SelectBox.SelectBoxStyle();
        selectStyle.font = font;
        selectStyle.fontColor = new Color(0.95f, 0.97f, 1f, 1f);
        selectStyle.background = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.20f, 0.26f, 0.36f, 1f))));
        selectStyle.scrollStyle = new com.badlogic.gdx.scenes.scene2d.ui.ScrollPane.ScrollPaneStyle();
        selectStyle.listStyle = new com.badlogic.gdx.scenes.scene2d.ui.List.ListStyle();
        selectStyle.listStyle.font = font;
        selectStyle.listStyle.fontColorSelected = new Color(1f, 1f, 1f, 1f);
        selectStyle.listStyle.fontColorUnselected = new Color(0.85f, 0.88f, 0.95f, 1f);
        selectStyle.listStyle.selection = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.25f, 0.45f, 0.65f, 1f))));
        skin.add("default", selectStyle);

        // TextField / TextArea
        TextField.TextFieldStyle textFieldStyle = new TextField.TextFieldStyle();
        textFieldStyle.font = font;
        textFieldStyle.fontColor = new Color(0.95f, 0.97f, 1f, 1f);
        textFieldStyle.messageFontColor = new Color(0.5f, 0.55f, 0.62f, 1f);
        textFieldStyle.background = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.14f, 0.17f, 0.22f, 1f))));
        textFieldStyle.background.setMinHeight(28);
        textFieldStyle.cursor = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.8f, 0.9f, 1f, 1f))));
        textFieldStyle.cursor.setMinWidth(2);
        textFieldStyle.selection = new TextureRegionDrawable(
                new TextureRegion(solidTexture(new Color(0.3f, 0.45f, 0.7f, 0.6f))));
        skin.add("default", textFieldStyle);

        return skin;
    }

    private static Drawable solidDrawable(float r, float g, float b, float a) {
        return new TextureRegionDrawable(new TextureRegion(solidTexture(new Color(r, g, b, a))));
    }

    private static Texture solidTexture(Color color) {
        Pixmap pixmap = new Pixmap(4, 4, Pixmap.Format.RGBA8888);
        pixmap.setColor(color);
        pixmap.fill();
        return new Texture(pixmap);
    }

    /** 程序生成棋盘纹理。 */
    private static Texture createCheckerTexture(int size, int cells) {
        Pixmap pixmap = new Pixmap(size, size, Pixmap.Format.RGBA8888);
        int cell = size / cells;
        for (int y = 0; y < cells; y++) {
            for (int x = 0; x < cells; x++) {
                pixmap.setColor(((x + y) % 2 == 0) ? new Color(0.9f, 0.9f, 0.92f, 1f)
                        : new Color(0.25f, 0.3f, 0.38f, 1f));
                pixmap.fillRectangle(x * cell, y * cell, cell, cell);
            }
        }
        Texture texture = new Texture(pixmap);
        pixmap.dispose();
        return texture;
    }
}
