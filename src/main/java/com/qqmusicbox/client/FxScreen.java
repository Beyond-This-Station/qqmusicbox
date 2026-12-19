package com.qqmusicbox.client;

import com.qqmusicbox.ClientConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Effect rack: preset picker, 5 band EQ, reverb / delay / width / compressor, save your own preset. */
public final class FxScreen extends Screen {

    private final Screen parent;
    private EditBox nameBox;
    private Button presetButton;
    private final List<ClientConfig.FxPreset> active = new ArrayList<>();
    private int presetIndex;

    public FxScreen(Screen parent) {
        super(Component.literal("音效预设"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ClientConfig cfg = ClientConfig.get();
        refreshPresets(cfg);
        int cx = width / 2;
        int y = height / 2 - 108;

        presetButton = addRenderableWidget(Button.builder(Component.literal("预设: " + cfg.fxPreset), b -> {
            presetIndex = (presetIndex + 1) % active.size();
            applyPreset(ClientConfig.get());
        }).bounds(cx - 150, y, 145, 20).build());

        addRenderableWidget(Button.builder(onOff("效果器", cfg.fxEnabled), b -> {
            cfg.fxEnabled = !cfg.fxEnabled;
            b.setMessage(onOff("效果器", cfg.fxEnabled));
            cfg.save();
            ClientMusic.refreshFx();
        }).bounds(cx + 5, y, 145, 20).build());

        // ---- EQ
        addRenderableWidget(new Slider(cx - 150, y + 24, 300, 20, "前级 dB", cfg.fxPreamp, -12, 12) {
            @Override
            void apply(int v) {
                cfg.fxPreamp = v;
            }
        });
        addRenderableWidget(new Slider(cx - 150, y + 46, 300, 20, "低音 60Hz", cfg.fxBass, -12, 12) {
            @Override
            void apply(int v) {
                cfg.fxBass = v;
            }
        });
        addRenderableWidget(new Slider(cx - 150, y + 68, 300, 20, "中低 250Hz", cfg.fxLow, -12, 12) {
            @Override
            void apply(int v) {
                cfg.fxLow = v;
            }
        });
        addRenderableWidget(new Slider(cx - 150, y + 90, 300, 20, "中频 1kHz", cfg.fxMid, -12, 12) {
            @Override
            void apply(int v) {
                cfg.fxMid = v;
            }
        });
        addRenderableWidget(new Slider(cx - 150, y + 112, 300, 20, "中高 4kHz", cfg.fxHigh, -12, 12) {
            @Override
            void apply(int v) {
                cfg.fxHigh = v;
            }
        });
        addRenderableWidget(new Slider(cx - 150, y + 134, 300, 20, "高音 12kHz", cfg.fxAir, -12, 12) {
            @Override
            void apply(int v) {
                cfg.fxAir = v;
            }
        });
        addRenderableWidget(new Slider(cx - 150, y + 156, 300, 20, "混响 %", cfg.fxReverb, 0, 100) {
            @Override
            void apply(int v) {
                cfg.fxReverb = v;
            }
        });

        // ---- second column of the rack
        addRenderableWidget(new Slider(cx - 150, y + 178, 300, 20, "回声 %", cfg.fxDelay, 0, 100) {
            @Override
            void apply(int v) {
                cfg.fxDelay = v;
            }
        });
        addRenderableWidget(new Slider(cx - 150, y + 200, 300, 20, "立体声宽度 %", cfg.fxWidth, 0, 200) {
            @Override
            void apply(int v) {
                cfg.fxWidth = v;
            }
        });
        addRenderableWidget(new Slider(cx - 150, y + 222, 300, 20, "压缩 %", cfg.fxComp, 0, 100) {
            @Override
            void apply(int v) {
                cfg.fxComp = v;
            }
        });

        nameBox = new EditBox(font, cx - 150, y + 246, 145, 20, Component.literal("预设名"));
        nameBox.setMaxLength(16);
        nameBox.setHint(Component.literal("自定义预设名"));
        addRenderableWidget(nameBox);
        addRenderableWidget(Button.builder(Component.literal("保存为预设"), b -> savePreset())
                .bounds(cx + 5, y + 246, 145, 20).build());
        addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                .bounds(cx - 150, y + 270, 300, 20).build());
    }

    private void refreshPresets(ClientConfig cfg) {
        active.clear();
        active.addAll(cfg.allPresets().values());
        presetIndex = 0;
        int i = 0;
        for (String name : cfg.allPresets().keySet()) {
            if (name.equals(cfg.fxPreset)) {
                presetIndex = i;
                break;
            }
            i++;
        }
        if (presetIndex >= active.size()) presetIndex = 0;
    }

    private void applyPreset(ClientConfig cfg) {
        if (active.isEmpty()) return;
        ClientConfig.FxPreset p = active.get(presetIndex);
        cfg.fxPreamp = p.preamp;
        cfg.fxBass = p.bass;
        cfg.fxLow = p.low;
        cfg.fxMid = p.mid;
        cfg.fxHigh = p.high;
        cfg.fxAir = p.air;
        cfg.fxReverb = p.reverb;
        cfg.fxDelay = p.delay;
        cfg.fxWidth = p.width;
        cfg.fxComp = p.comp;
        String name = "原声";
        int i = 0;
        for (Map.Entry<String, ClientConfig.FxPreset> e : cfg.allPresets().entrySet()) {
            if (i++ == presetIndex) {
                name = e.getKey();
                break;
            }
        }
        cfg.fxPreset = name;
        cfg.save();
        ClientMusic.refreshFx();
        if (presetButton != null) presetButton.setMessage(Component.literal("预设: " + cfg.fxPreset));
        rebuildWidgets();
    }

    private void savePreset() {
        ClientConfig cfg = ClientConfig.get();
        String name = nameBox.getValue().trim();
        if (name.isEmpty()) name = "我的预设";
        cfg.presets.put(name, new ClientConfig.FxPreset(cfg.fxPreamp, cfg.fxBass, cfg.fxLow, cfg.fxMid,
                cfg.fxHigh, cfg.fxAir, cfg.fxReverb, cfg.fxDelay, cfg.fxWidth, cfg.fxComp));
        cfg.fxPreset = name;
        cfg.save();
        refreshPresets(cfg);
        if (presetButton != null) presetButton.setMessage(Component.literal("预设: " + name));
        rebuildWidgets();
    }

    private static Component onOff(String label, boolean value) {
        return Component.literal(label + ": " + (value ? "开" : "关"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, Component.literal("音效设置（本地实时处理）"),
                width / 2, height / 2 - 122, 0xFFFFFFFF);
        graphics.drawCenteredString(font, Component.literal("预设会覆盖下面所有推子，调完可以存成自己的"),
                width / 2, height / 2 - 110, 0xFF808080);
        for (var renderable : this.renderables) {
            renderable.render(graphics, mouseX, mouseY, partialTick);
        }
    }

    @Override
    public void onClose() {
        ClientConfig.get().save();
        ClientMusic.refreshFx();
        minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private abstract static class Slider extends AbstractSliderButton {
        private final String label;
        private final int min;
        private final int max;

        Slider(int x, int y, int w, int h, String label, int value, int min, int max) {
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
            ClientMusic.refreshFx();
        }
    }
}
