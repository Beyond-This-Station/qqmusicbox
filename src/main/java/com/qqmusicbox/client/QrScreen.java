package com.qqmusicbox.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.qqmusicbox.QQMusicBox;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayInputStream;

/** Shows the QQ login QR code that the server sent us. */
public final class QrScreen extends Screen {

    private static final ResourceLocation TEX = ResourceLocation.fromNamespaceAndPath(QQMusicBox.MODID, "qr");
    private static final int SIZE = 192;

    private byte[] png;
    private String text;
    private boolean textureReady;
    private int texW = SIZE;
    private int texH = SIZE;

    public QrScreen(byte[] png, String text) {
        super(Component.literal("QQ音乐登录"));
        this.png = png;
        this.text = text;
        upload();
    }

    public void setText(String text) {
        this.text = text;
    }

    public void setImage(byte[] png) {
        this.png = png;
        upload();
    }

    private void upload() {
        if (png == null || png.length == 0) return;
        try {
            // the DynamicTexture takes ownership of the NativeImage and closes it on release
            NativeImage image = NativeImage.read(new ByteArrayInputStream(png));
            texW = Math.max(1, image.getWidth());
            texH = Math.max(1, image.getHeight());
            DynamicTexture texture = new DynamicTexture(image);
            texture.setFilter(false, false);
            Minecraft.getInstance().getTextureManager().register(TEX, texture);
            textureReady = true;
        } catch (Exception e) {
            QQMusicBox.LOG.warn("[QQMusic] 二维码解码失败: {}", e.toString());
            textureReady = false;
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        int cx = width / 2;
        int panelW = SIZE + 48;
        int panelH = SIZE + 96;
        int left = cx - panelW / 2;
        int top = height / 2 - panelH / 2;
        graphics.fill(left, top, left + panelW, top + panelH, 0xE0101010);
        graphics.fill(left, top, left + panelW, top + 1, 0xFF3A6EA5);
        graphics.fill(left, top + panelH - 1, left + panelW, top + panelH, 0xFF3A6EA5);

        graphics.drawCenteredString(font, Component.literal("扫码登录"), cx, top + 10, 0xFFFFFFFF);
        int imgX = cx - SIZE / 2;
        int imgY = top + 28;
        if (textureReady) {
            // white quiet zone first: scanners need a margin around the code
            graphics.fill(imgX - 8, imgY - 8, imgX + SIZE + 8, imgY + SIZE + 8, 0xFFFFFFFF);
            // textureWidth/Height are the *UV span*, so passing SIZE maps the whole texture once
            graphics.blit(TEX, imgX, imgY, 0, 0, SIZE, SIZE, SIZE, SIZE);
        } else {
            graphics.fill(imgX, imgY, imgX + SIZE, imgY + SIZE, 0xFF202020);
            graphics.drawCenteredString(font, Component.literal("二维码加载失败"), cx, imgY + SIZE / 2, 0xFFFF5555);
        }
        graphics.drawCenteredString(font, Component.literal(text), cx, imgY + SIZE + 10, 0xFFCCCCCC);
        graphics.drawCenteredString(font, Component.literal("按 ESC 关闭（登录会在后台继续）"), cx, imgY + SIZE + 26, 0xFF808080);
        for (var renderable : this.renderables) {
            renderable.render(graphics, mouseX, mouseY, partialTick);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
