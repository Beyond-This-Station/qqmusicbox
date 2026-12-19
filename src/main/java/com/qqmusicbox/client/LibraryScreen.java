package com.qqmusicbox.client;

import com.qqmusicbox.ClientConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** "My music" hub: favourites, playlists, album search, red heart, settings. */
public final class LibraryScreen extends Screen {

    private final Screen parent;
    private EditBox albumBox;

    public LibraryScreen(Screen parent) {
        super(Component.literal("我的音乐"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int cx = width / 2;
        int y = height / 2 - 92;

        addRenderableWidget(Button.builder(Component.literal("我喜欢"), b -> send("qqmusic fav"))
                .bounds(cx - 160, y, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("我的歌单"), b -> send("qqmusic lists"))
                .bounds(cx - 55, y, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("播放队列"), b -> send("qqmusic list"))
                .bounds(cx + 50, y, 100, 20).build());

        addRenderableWidget(Button.builder(Component.literal("当前歌曲所在专辑"), b -> send("qqmusic album"))
                .bounds(cx - 160, y + 26, 150, 20).build());
        addRenderableWidget(Button.builder(Component.literal("收藏 / 取消收藏当前歌曲"), b -> send("qqmusic like"))
                .bounds(cx + 6, y + 26, 144, 20).build());

        albumBox = new EditBox(font, cx - 160, y + 58, 200, 20, Component.literal("专辑"));
        albumBox.setMaxLength(40);
        albumBox.setHint(Component.literal("输入专辑名 / 歌手"));
        addRenderableWidget(albumBox);
        addRenderableWidget(Button.builder(Component.literal("搜专辑"), b -> {
            if (!albumBox.getValue().trim().isEmpty()) {
                send("qqmusic albums " + albumBox.getValue().trim());
            }
        }).bounds(cx + 50, y + 58, 100, 20).build());

        addRenderableWidget(Button.builder(Component.literal("歌词设置"), b -> {
            ClientConfig.get().save();
            Minecraft.getInstance().setScreen(new LyricsScreen(this));
        }).bounds(cx - 160, y + 90, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("音效设置"), b -> {
            ClientConfig.get().save();
            Minecraft.getInstance().setScreen(new FxScreen(this));
        }).bounds(cx - 55, y + 90, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                .bounds(cx + 50, y + 90, 100, 20).build());

        addRenderableWidget(Button.builder(Component.literal("音质 320"), b -> send("qqmusic quality 320"))
                .bounds(cx - 160, y + 122, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("音质 128"), b -> send("qqmusic quality 128"))
                .bounds(cx - 55, y + 122, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("退出登录"), b -> send("qqmusic logout"))
                .bounds(cx + 50, y + 122, 100, 20).build());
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
        int top = height / 2 - 100;
        graphics.fill(cx - 170, top - 26, cx + 170, top + 160, 0xE0101010);
        graphics.fill(cx - 170, top - 26, cx + 170, top - 25, 0xFF3A6EA5);
        graphics.drawCenteredString(font, Component.literal("我的音乐"), cx, top - 20, 0xFFFFFFFF);
        graphics.drawCenteredString(font, Component.literal(ClientMusic.accountLine()), cx, top - 9, 0xFF8FE3FF);
        for (var renderable : this.renderables) {
            renderable.render(graphics, mouseX, mouseY, partialTick);
        }
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
