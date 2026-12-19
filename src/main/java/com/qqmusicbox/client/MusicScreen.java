package com.qqmusicbox.client;

import com.qqmusicbox.ClientConfig;
import com.qqmusicbox.QQMusicBox;import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** The in-game music box: point-and-click control instead of typing commands. */
public final class MusicScreen extends Screen {

    private EditBox searchBox;
    private Button pauseButton;
    private Button muteButton;

    public MusicScreen() {
        super(Component.literal("QQ音乐盒"));
    }

    @Override
    protected void init() {
        int cx = width / 2;
        int y = height / 2 - 70;

        searchBox = new EditBox(font, cx - 100, y, 200, 20, Component.literal("搜索"));
        searchBox.setMaxLength(60);
        searchBox.setHint(Component.literal("输入歌名 / 歌手，回车播放"));
        addRenderableWidget(searchBox);

        addRenderableWidget(Button.builder(Component.literal("点歌"), b -> send("qqmusic play " + searchBox.getValue()))
                .bounds(cx - 100, y + 24, 64, 20).build());
        addRenderableWidget(Button.builder(Component.literal("搜索列表"), b -> {
            send("qqmusic search " + searchBox.getValue());
            onClose();
        }).bounds(cx - 32, y + 24, 64, 20).build());
        addRenderableWidget(Button.builder(Component.literal("队列"), b -> {
            send("qqmusic list");
            onClose();
        }).bounds(cx + 36, y + 24, 64, 20).build());

        pauseButton = addRenderableWidget(Button.builder(Component.literal("暂停"), b -> {
            send(ClientMusic.isPlaying() ? "qqmusic pause" : "qqmusic resume");
        }).bounds(cx - 100, y + 52, 64, 20).build());
        addRenderableWidget(Button.builder(Component.literal("下一首"), b -> send("qqmusic next"))
                .bounds(cx - 32, y + 52, 64, 20).build());
        addRenderableWidget(Button.builder(Component.literal("停止"), b -> send("qqmusic stop"))
                .bounds(cx + 36, y + 52, 64, 20).build());

        addRenderableWidget(Button.builder(Component.literal("微信扫码登录"), b -> send("qqmusic login wx"))
                .bounds(cx - 100, y + 80, 96, 20).build());
        muteButton = addRenderableWidget(Button.builder(muteLabel(), b -> {
            ClientMusic.toggleMute();
            muteButton.setMessage(muteLabel());
        }).bounds(cx + 4, y + 80, 96, 20).build());

        addRenderableWidget(new AbstractSliderButton(cx - 100, y + 108, 200, 20,
                Component.literal("我的音量: " + ClientMusic.volume() + "%"), ClientMusic.volume() / 100.0) {
            @Override
            protected void updateMessage() {
                setMessage(Component.literal("我的音量: " + (int) Math.round(value * 100) + "%"));
            }

            @Override
            protected void applyValue() {
                ClientMusic.setVolume((int) Math.round(value * 100));
            }
        });

        addRenderableWidget(Button.builder(Component.literal("歌词设置"), b -> {
            ClientConfig.get().save();
            minecraft.setScreen(new LyricsScreen(this));
        }).bounds(cx - 100, y + 136, 96, 20).build());

        addRenderableWidget(Button.builder(Component.literal("音效设置"), b -> {
            ClientConfig.get().save();
            minecraft.setScreen(new FxScreen(this));
        }).bounds(cx + 4, y + 136, 96, 20).build());

        addRenderableWidget(Button.builder(Component.literal("我的音乐"), b ->
                minecraft.setScreen(new LibraryScreen(this)))
                .bounds(cx - 100, y + 164, 96, 20).build());

        addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
                .bounds(cx + 4, y + 164, 96, 20).build());
    }

    private Component muteLabel() {
        return Component.literal(ClientMusic.muted() ? "取消静音" : "静音");
    }

    private void send(String command) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.connection != null) {
            mc.player.connection.sendCommand(command);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        int cx = width / 2;
        int top = height / 2 - 86;
        graphics.fill(cx - 120, top, cx + 120, top + 285, 0xD0101010);
        graphics.fill(cx - 120, top, cx + 120, top + 1, 0xFF3A6EA5);
        graphics.drawCenteredString(font, Component.literal("QQ音乐盒"), cx, top + 8, 0xFFFFFFFF);
        graphics.drawCenteredString(font, Component.literal(ClientMusic.accountLine()), cx, 6, 0xFF8FE3FF);

        int infoY = top + 2 - 18;
        graphics.drawCenteredString(font, Component.literal(infoLine()), cx, infoY, 0xFFB0D0FF);
        graphics.drawCenteredString(font, Component.literal(progressLine()), cx, infoY + 10, 0xFF909090);

        for (var renderable : this.renderables) {
            renderable.render(graphics, mouseX, mouseY, partialTick);
        }
        if (pauseButton != null) {
            pauseButton.setMessage(Component.literal(ClientMusic.isPlaying() ? "暂停" : "继续"));
        }
        if (muteButton != null) {
            muteButton.setMessage(muteLabel());
        }
    }

    private String infoLine() {
        if (!ClientMusic.isPlaying() && ClientMusic.title().isEmpty()) {
            return "当前没有播放（在下面输入歌名点歌，或先扫码登录）";
        }
        String t = ClientMusic.title();
        String a = ClientMusic.artist();
        return a.isEmpty() ? t : t + " - " + a;
    }

    private String progressLine() {
        if (ClientMusic.title().isEmpty()) return "";
        int pos = ClientMusic.positionMs() / 1000;
        int dur = ClientMusic.durationMs() / 1000;
        int pct = ClientMusic.totalBytes() <= 0 ? 0 : (int) (100L * ClientMusic.buffered() / ClientMusic.totalBytes());
        String state = ClientMusic.isPlaying() ? "播放中" : "已停止";
        return String.format("%s  %d:%02d / %d:%02d   已缓冲 %d%%   服务端音量 %d%%",
                state, pos / 60, pos % 60, dur / 60, dur % 60, Math.min(100, pct), ClientMusic.serverVolume());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
