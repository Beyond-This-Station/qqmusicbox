package com.qqmusicbox.client;

import com.qqmusicbox.net.Msg;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Generic scrollable list used for songs, playlists and albums. Each row carries the command the
 * server handed out, so the same screen works for every kind of result.
 */
public final class ListScreen extends Screen {

    private static final int ROW_H = 20;

    private Msg.ListPacket packet;
    private String header;
    private int scroll;
    private String toast = "";
    private long toastUntil;
    /** throttles rapid clicks: each one is sent as a packet, not as a chat command */
    private long lastSend;

    public ListScreen(Msg.ListPacket packet) {
        super(Component.literal(packet.title));
        this.packet = packet;
        this.header = packet.title;
    }

    public void update(Msg.ListPacket p) {
        this.packet = p;
        this.header = p.title;
        this.scroll = 0;
    }

    @Override
    protected void init() {
        addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
                .bounds(width / 2 - 50, height - 32, 100, 20).build());
    }

    private int visibleRows() {
        return Math.max(1, (height - 120) / ROW_H);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        int left = width / 2 - 190;
        int right = width / 2 + 190;
        int top = 44;
        int bottom = height - 44;

        graphics.fill(left - 4, top - 28, right + 4, bottom + 8, 0xE0101010);
        graphics.fill(left - 4, top - 28, right + 4, top - 27, 0xFF3A6EA5);
        graphics.drawCenteredString(font, Component.literal(header), width / 2, top - 22, 0xFFFFFFFF);
        graphics.drawCenteredString(font,
                Component.literal("共 " + packet.size() + " 项 · 滚轮翻页 · 点击=加入队列（可连续点） · Shift+点击=立即播放"),
                width / 2, top - 10, 0xFF808080);

        int n = packet.size();
        int shown = visibleRows();
        graphics.enableScissor(left, top, right, bottom);
        for (int i = 0; i < shown; i++) {
            int idx = scroll + i;
            if (idx >= n) break;
            int y = top + i * ROW_H;
            boolean hover = mouseX >= left && mouseX <= right && mouseY >= y && mouseY < y + ROW_H;
            if (hover) {
                graphics.fill(left, y, right, y + ROW_H - 1, 0x40FFFFFF);
            } else if (i % 2 == 1) {
                graphics.fill(left, y, right, y + ROW_H - 1, 0x18FFFFFF);
            }
            String label = font.plainSubstrByWidth(packet.labels[idx], right - left - 90);
            graphics.drawString(font, label, left + 6, y + 6, 0xFFFFFFFF, false);
            String sub = font.plainSubstrByWidth(packet.subs[idx], 90);
            graphics.drawString(font, sub, right - 6 - font.width(sub), y + 6, 0xFF9AA0A6, false);
        }
        graphics.disableScissor();

        if (n > shown) {
            int barH = bottom - top;
            int thumb = Math.max(16, barH * shown / n);
            int maxScroll = n - shown;
            int pos = maxScroll == 0 ? 0 : (barH - thumb) * scroll / maxScroll;
            graphics.fill(right + 2, top, right + 5, bottom, 0x30FFFFFF);
            graphics.fill(right + 2, top + pos, right + 5, top + pos + thumb, 0xFF6EA8DC);
        }

        for (var renderable : this.renderables) {
            renderable.render(graphics, mouseX, mouseY, partialTick);
        }

        if (System.currentTimeMillis() < toastUntil) {
            int w = font.width(toast) + 16;
            int x = width / 2 - w / 2;
            int y = bottom + 2;
            graphics.fill(x, y, x + w, y + 16, 0xE0204020);
            graphics.drawString(font, toast, x + 8, y + 4, 0xFFB8F0B8, false);
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int maxScroll = Math.max(0, packet.size() - visibleRows());
        scroll = Math.max(0, Math.min(maxScroll, scroll - (int) Math.signum(scrollY)));
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int left = width / 2 - 190;
        int right = width / 2 + 190;
        int top = 44;
        int bottom = height - 44;
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (mouseX < left || mouseX > right || mouseY < top || mouseY > bottom) return false;
        int idx = scroll + (int) ((mouseY - top) / ROW_H);
        if (idx < 0 || idx >= packet.size()) return false;
        String command = packet.commands[idx];
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return false;
        boolean immediate = button == 1 || hasShiftDown();

        // Rows that add a song by index talk to the mod channel directly. Chat commands are
        // rate limited by the vanilla server (kick reason "滥发消息"), packets are not.
        java.util.regex.Matcher pick =
                java.util.regex.Pattern.compile("qqmusic\\s+add\\s+(\\d+)").matcher(command);
        if (pick.find()) {
            long now = System.currentTimeMillis();
            if (now - lastSend < 80L) return true;          // ignore machine-gun clicks
            lastSend = now;
            Msg.toServer(new Msg.PickPacket(Integer.parseInt(pick.group(1)), immediate));
            if (immediate) {
                onClose();
            } else {
                toast = "已加入队列：" + font.plainSubstrByWidth(packet.labels[idx], 220);
                toastUntil = now + 1500L;
                if (idx + 1 < packet.size()) {
                    scroll = Math.min(scroll + 1, Math.max(0, packet.size() - visibleRows()));
                }
            }
            return true;
        }

        if (immediate) {
            // Shift+click (or right click) plays the track right away and returns to the world
            command = command.replaceFirst(" add ", " play ");
        }
        if (!command.startsWith("/")) command = "/" + command;
        mc.player.connection.sendCommand(command.startsWith("/") ? command.substring(1) : command);
        if (immediate) {
            onClose();
        } else {
            String name = packet.labels[idx];
            toast = "已发送：" + font.plainSubstrByWidth(name, 220);
            toastUntil = System.currentTimeMillis() + 1500L;
        }
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
