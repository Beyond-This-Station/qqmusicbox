package com.qqmusicbox.client;

import com.qqmusicbox.ClientConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Lyric overlay settings: show/hide, translation, lines, size, position, colour, direction. */
public final class LyricsScreen extends Screen {

    private static final String[] PALETTE = {
            "#8FE3FF", "#FFFFFF", "#FFD966", "#FF9AA2", "#B5EAD7", "#C7B9FF", "#FFB86C", "#7CFFB2"
    };

    private final Screen parent;

    public LyricsScreen(Screen parent) {
        super(Component.literal("歌词显示"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ClientConfig cfg = ClientConfig.get();
        int cx = width / 2;
        int y = height / 2 - 96;

        addRenderableWidget(Button.builder(onOff("显示歌词", cfg.lyricsEnabled), b -> {
            cfg.lyricsEnabled = !cfg.lyricsEnabled;
            b.setMessage(onOff("显示歌词", cfg.lyricsEnabled));
            cfg.save();
        }).bounds(cx - 150, y, 145, 20).build());

        addRenderableWidget(Button.builder(onOff("显示翻译", cfg.lyricsTrans), b -> {
            cfg.lyricsTrans = !cfg.lyricsTrans;
            b.setMessage(onOff("显示翻译", cfg.lyricsTrans));
            cfg.save();
        }).bounds(cx + 5, y, 145, 20).build());

        addRenderableWidget(Button.builder(onOff("文字阴影", cfg.lyricsShadow), b -> {
            cfg.lyricsShadow = !cfg.lyricsShadow;
            b.setMessage(onOff("文字阴影", cfg.lyricsShadow));
            cfg.save();
        }).bounds(cx - 150, y + 24, 145, 20).build());

        addRenderableWidget(Button.builder(Component.literal("方向: " + ("v".equals(cfg.lyricsDirection) ? "竖排" : "横排")), b -> {
            cfg.lyricsDirection = "v".equals(cfg.lyricsDirection) ? "h" : "v";
            b.setMessage(Component.literal("方向: " + ("v".equals(cfg.lyricsDirection) ? "竖排" : "横排")));
            cfg.save();
        }).bounds(cx + 5, y + 24, 145, 20).build());

        addRenderableWidget(new Slider(cx - 150, y + 48, 300, 20, "行数", cfg.lyricsLines, 1, 9, 0) {
            @Override
            void apply(int v) {
                cfg.lyricsLines = v;
            }
        });

        addRenderableWidget(new Slider(cx - 150, y + 72, 300, 20, "大小 %", cfg.lyricsScale, 50, 250, 0) {
            @Override
            void apply(int v) {
                cfg.lyricsScale = v;
            }
        });

        addRenderableWidget(new Slider(cx - 150, y + 96, 300, 20, "水平位置 %", cfg.lyricsX, 0, 100, 0) {
            @Override
            void apply(int v) {
                cfg.lyricsX = v;
            }
        });

        addRenderableWidget(new Slider(cx - 150, y + 120, 300, 20, "垂直位置 %", cfg.lyricsY, 0, 100, 0) {
            @Override
            void apply(int v) {
                cfg.lyricsY = v;
            }
        });

        addRenderableWidget(Button.builder(Component.literal("文字颜色: " + cfg.lyricsColor), b -> {
            cfg.lyricsColor = nextColor(cfg.lyricsColor);
            b.setMessage(Component.literal("文字颜色: " + cfg.lyricsColor));
            cfg.save();
        }).bounds(cx - 150, y + 144, 145, 20).build());

        addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                .bounds(cx + 5, y + 144, 145, 20).build());
    }

    private static String nextColor(String current) {
        for (int i = 0; i < PALETTE.length; i++) {
            if (PALETTE[i].equalsIgnoreCase(current)) {
                return PALETTE[(i + 1) % PALETTE.length];
            }
        }
        return PALETTE[0];
    }

    private static Component onOff(String label, boolean value) {
        return Component.literal(label + ": " + (value ? "开" : "关"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, Component.literal("歌词显示设置"), width / 2, height / 2 - 112, 0xFFFFFFFF);
        graphics.drawCenteredString(font,
                Component.literal("歌词由服务端同步，位置按屏幕百分比计算"), width / 2, height / 2 - 100, 0xFF808080);
        for (var renderable : this.renderables) {
            renderable.render(graphics, mouseX, mouseY, partialTick);
        }
    }

    @Override
    public void onClose() {
        ClientConfig.get().save();
        minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** Simple integer slider that writes straight into the config. */
    private abstract static class Slider extends AbstractSliderButton {
        private final String label;
        private final int min;
        private final int max;

        Slider(int x, int y, int w, int h, String label, int value, int min, int max, int step) {
            super(x, y, w, h, Component.literal(label + ": " + value), (value - min) / (double) (max - min));
            this.label = label;
            this.min = min;
            this.max = max;
        }

        abstract void apply(int value);

        private int current() {
            return (int) Math.round(min + value * (max - min));
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(label + ": " + current()));
        }

        @Override
        protected void applyValue() {
            apply(current());
            ClientConfig.get().save();
        }
    }
}
