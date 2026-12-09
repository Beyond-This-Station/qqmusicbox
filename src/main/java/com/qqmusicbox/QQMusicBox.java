package com.qqmusicbox;

import com.qqmusicbox.net.Msg;
import com.qqmusicbox.server.MusicServer;
import com.qqmusicbox.server.QqCommand;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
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

    public QQMusicBox() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        modBus.addListener(QQMusicBox::commonSetup);

        MinecraftForge.EVENT_BUS.addListener(QQMusicBox::onServerStarted);
        MinecraftForge.EVENT_BUS.addListener(QQMusicBox::onServerStopping);
        MinecraftForge.EVENT_BUS.addListener(QQMusicBox::onServerTick);
        MinecraftForge.EVENT_BUS.addListener(QQMusicBox::onRegisterCommands);
        MinecraftForge.EVENT_BUS.addListener(QQMusicBox::onPlayerJoin);
    }

    private static void commonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(Msg::register);
    }

    private static void onServerStarted(ServerStartedEvent event) {
        MusicServer.init(event.getServer());
    }

    private static void onServerStopping(ServerStoppingEvent event) {
        MusicServer.shutdown();
    }

    private static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            MusicServer.onTick();
        }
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
