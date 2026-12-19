package com.qqmusicbox.client;

import com.qqmusicbox.ClientConfig;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;

/** Bottom-left now-playing card with a progress bar. */
public final class MusicHud implements LayeredDraw.Layer {

    @Override
    public void render(GuiGraphics graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui) return;
        if (!ClientConfig.get().showHud) return;
        int screenWidth = graphics.guiWidth();
        int screenHeight = graphics.guiHeight();

        String status = ClientMusic.statusText();
        boolean playing = ClientMusic.isPlaying();
        if (!playing && status.isEmpty()) return;

        int x = 6;
        int y = screenHeight - 54;
        int w = 150;

        graphics.fill(x - 2, y - 2, x + w, y + 34, 0x80101010);
        graphics.fill(x - 2, y - 2, x - 1, y + 34, ClientMusic.muted() ? 0xFF884444 : 0xFF4A90D9);

        if (playing) {
            String title = ClientMusic.title();
            if (title.length() > 22) title = title.substring(0, 21) + "…";
            String artist = ClientMusic.artist();
            if (artist.length() > 24) artist = artist.substring(0, 23) + "…";
            graphics.drawString(mc.font, "♪ " + title, x + 3, y + 1, 0xFFFFFFFF, false);
            graphics.drawString(mc.font, artist, x + 3, y + 11, 0xFFA0C0E0, false);

            int pos = ClientMusic.positionMs();
            int dur = Math.max(1, ClientMusic.durationMs());
            int barY = y + 22;
            int barW = w - 8;
            graphics.fill(x + 3, barY, x + 3 + barW, barY + 3, 0x40FFFFFF);
            int filled = (int) ((long) barW * Math.min(pos, dur) / dur);
            graphics.fill(x + 3, barY, x + 3 + filled, barY + 3, 0xFF66BBFF);

            int bufferedPct = ClientMusic.totalBytes() <= 0 ? 0
                    : (int) (100L * ClientMusic.buffered() / ClientMusic.totalBytes());
            String right = time(pos) + " / " + time(dur) + "  " + bufferedPct + "%";
            graphics.drawString(mc.font, right, x + w - 3 - mc.font.width(right), y + 26, 0xFF808080, false);
        } else {
            graphics.drawString(mc.font, status, x + 3, y + 4, 0xFFFFD070, false);
        }
    }

    private static String time(int ms) {
        int s = ms / 1000;
        return String.format("%d:%02d", s / 60, s % 60);
    }
}
