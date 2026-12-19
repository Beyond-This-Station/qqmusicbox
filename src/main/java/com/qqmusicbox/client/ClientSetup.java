package com.qqmusicbox.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.qqmusicbox.QQMusicBox;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.lwjgl.glfw.GLFW;

/** Client only registrations: the F8 key and the now-playing overlay. */
@EventBusSubscriber(modid = QQMusicBox.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class ClientSetup {

    public static final KeyMapping OPEN = new KeyMapping("key.qqmusicbox.open", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F8, "key.categories.qqmusicbox");

    private ClientSetup() {
    }

    @SubscribeEvent
    public static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(OPEN);
    }

    @SubscribeEvent
    public static void registerOverlays(RegisterGuiLayersEvent event) {
        event.registerAboveAll(ResourceLocation.fromNamespaceAndPath(QQMusicBox.MODID, "qqmusicbox_hud"), new MusicHud());
        event.registerAboveAll(ResourceLocation.fromNamespaceAndPath(QQMusicBox.MODID, "qqmusicbox_lyrics"), new LyricsHud());
    }
}
