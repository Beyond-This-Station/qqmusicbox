package com.qqmusicbox.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.qqmusicbox.ClientConfig;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;

/**
 * Synced lyric overlay. Position / size / colour / translation / line count / direction all come
 * from {@code qqmusicbox-client.json} and can be changed in the in-game settings screen.
 */
public final class LyricsHud implements LayeredDraw.Layer {

    private static final int LINE_H = 12;
    private static final int TRANS_H = 10;

    @Override
    public void render(GuiGraphics graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui) return;
        ClientConfig cfg = ClientConfig.get();
        if (!cfg.lyricsEnabled) return;
        int screenWidth = graphics.guiWidth();
        int screenHeight = graphics.guiHeight();

        Lyrics lyrics = ClientMusic.lyrics();
        if (lyrics == null || lyrics.isEmpty()) return;

        int position = ClientMusic.positionMs();
        int current = lyrics.indexAt(position);
        if (current < 0) return;

        int total = Math.max(1, Math.min(9, cfg.lyricsLines));
        int center = total / 2;
        boolean showTrans = cfg.lyricsTrans;
        int lineH = LINE_H + (showTrans ? TRANS_H : 0);
        int blockH = total * lineH;

        int color = color(cfg.lyricsColor, 0xFF8FE3FF);
        int transColor = color(cfg.lyricsTransColor, 0xFF9AA0A6);
        int dim = (color & 0x00FFFFFF) | 0x88000000;
        int dimTrans = (transColor & 0x00FFFFFF) | 0x77000000;

        float scale = Math.max(0.5f, Math.min(2.5f, cfg.lyricsScale / 100f));
        float anchorX = screenWidth * Math.max(0, Math.min(100, cfg.lyricsX)) / 100f;
        float anchorY = screenHeight * Math.max(0, Math.min(100, cfg.lyricsY)) / 100f;

        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(anchorX, anchorY - blockH * scale / 2f, 0f);
        pose.scale(scale, scale, 1f);

        boolean vertical = "v".equalsIgnoreCase(cfg.lyricsDirection);
        for (int i = 0; i < total; i++) {
            int idx = current - center + i;
            if (idx < 0 || idx >= lyrics.size()) continue;
            boolean active = idx == current;
            int c = active ? color : dim;
            Lyrics.Line line = lyrics.get(idx);
            if (vertical) {
                drawVertical(graphics, mc, line, i - center, active, c, transColor, dimTrans, showTrans, cfg.lyricsShadow);
            } else {
                int y = i * lineH;
                int w = mc.font.width(line.text);
                graphics.drawString(mc.font, line.text, -w / 2, y, c, cfg.lyricsShadow);
                if (showTrans && line.trans != null && !line.trans.isEmpty()) {
                    pose.pushPose();
                    pose.translate(0, y + LINE_H - 1, 0);
                    pose.scale(0.75f, 0.75f, 1f);
                    int tw = mc.font.width(line.trans);
                    graphics.drawString(mc.font, line.trans, -tw / 2, 0, active ? transColor : dimTrans, cfg.lyricsShadow);
                    pose.popPose();
                }
            }
        }
        pose.popPose();
    }

    private void drawVertical(GuiGraphics graphics, Minecraft mc, Lyrics.Line line, int column,
                              boolean active, int color, int transColor, int dimTrans,
                              boolean showTrans, boolean shadow) {
        int x = column * 13;
        String text = line.text;
        for (int i = 0; i < text.length(); i++) {
            String ch = String.valueOf(text.charAt(i));
            int w = mc.font.width(ch);
            graphics.drawString(mc.font, ch, x - w / 2, i * LINE_H, color, shadow);
        }
        if (showTrans && line.trans != null && !line.trans.isEmpty()) {
            graphics.drawString(mc.font, line.trans, x + 11, 0, active ? transColor : dimTrans, shadow);
        }
    }

    /** "#RRGGBB" or "#AARRGGBB" to an ARGB int, falling back to {@code def}. */
    public static int color(String hex, int def) {
        if (hex == null) return def;
        String s = hex.trim();
        if (s.startsWith("#")) s = s.substring(1);
        try {
            if (s.length() == 6) {
                return 0xFF000000 | Integer.parseInt(s, 16);
            }
            if (s.length() == 8) {
                long v = Long.parseLong(s, 16);
                return (int) v;
            }
        } catch (Exception ignored) {
        }
        return def;
    }
}
