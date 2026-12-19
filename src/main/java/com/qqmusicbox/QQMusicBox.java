package com.qqmusicbox;

import com.qqmusicbox.net.Msg;
import com.qqmusicbox.server.MusicServer;
import com.qqmusicbox.server.QqCommand;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * QQ Music Box — server-wide QQ Music playback.
 * <p>
 * One account is logged in on the server (QR code shown in the client GUI), the server resolves and
 * caches the MP3, and every client receives the same audio and the same playback position.
 */
@Mod(QQMusicBox.MODID)
public final class QQMusicBox {

    public static final String MODID = "qqmusicbox";
    public static final String VERSION = "1.0.0";
    public static final String PROTOCOL = "1";
    public static final Logger LOG = LogManager.getLogger("QQMusicBox");

    public QQMusicBox(IEventBus modBus) {
        modBus.addListener(QQMusicBox::registerPayloads);

        NeoForge.EVENT_BUS.addListener(QQMusicBox::onServerStarted);
        NeoForge.EVENT_BUS.addListener(QQMusicBox::onServerStopping);
        NeoForge.EVENT_BUS.addListener(QQMusicBox::onServerTick);
        NeoForge.EVENT_BUS.addListener(QQMusicBox::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(QQMusicBox::onPlayerJoin);
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        Msg.register(event);
    }

    private static void onServerStarted(ServerStartedEvent event) {
        MusicServer.init(event.getServer());
    }

    private static void onServerStopping(ServerStoppingEvent event) {
        MusicServer.shutdown();
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        MusicServer.onTick();
    }

    private static void onRegisterCommands(RegisterCommandsEvent event) {
        QqCommand.register(event.getDispatcher());
    }

    private static void onPlayerJoin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            MusicServer.onPlayerJoin(player);
        }
    }
}
