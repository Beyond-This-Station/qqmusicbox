package com.qqmusicbox.net;

import com.qqmusicbox.QQMusicBox;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/**
 * All custom packets of the mod.
 * <p>
 * Both directions travel over the normal Minecraft connection, so nothing has to be
 * forwarded or opened on the server.
 */
public final class Msg {

    public static final ResourceLocation NAME = ResourceLocation.fromNamespaceAndPath(QQMusicBox.MODID, "main");
    /** upper bound for one audio chunk (the client asks for less than this) */
    public static final int MAX_CHUNK = 32768;

    private Msg() {
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(QQMusicBox.MODID, path);
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        // The mod is optional on the other side: a vanilla client can still join a server that
        // runs qqmusicbox (it simply receives no music), and a client with the mod can join a
        // server without it.
        PayloadRegistrar ch = event.registrar(QQMusicBox.PROTOCOL).optional();

        // ---------------------------------------------------------- client -> server
        ch.playToServer(AudioReqPacket.TYPE, AudioReqPacket.CODEC,
                (msg, ctx) -> {
                    if (ctx.player() instanceof ServerPlayer sender) {
                        com.qqmusicbox.server.MusicServer.onAudioRequest(msg, sender);
                    }
                });

        ch.playToServer(PickPacket.TYPE, PickPacket.CODEC,
                (msg, ctx) -> {
                    if (ctx.player() instanceof ServerPlayer sender) {
                        com.qqmusicbox.server.MusicServer.onPick(msg, sender);
                    }
                });

        // ---------------------------------------------------------- server -> client
        ch.playToClient(StatePacket.TYPE, StatePacket.CODEC, (msg, ctx) -> clientState(msg));
        ch.playToClient(AudioChunkPacket.TYPE, AudioChunkPacket.CODEC, (msg, ctx) -> clientChunk(msg));
        ch.playToClient(QrPacket.TYPE, QrPacket.CODEC, (msg, ctx) -> clientQr(msg));
        ch.playToClient(VolumePacket.TYPE, VolumePacket.CODEC, (msg, ctx) -> clientVolume(msg));
        ch.playToClient(LyricsPacket.TYPE, LyricsPacket.CODEC, (msg, ctx) -> clientLyrics(msg));
        ch.playToClient(ListPacket.TYPE, ListPacket.CODEC, (msg, ctx) -> clientList(msg));
        ch.playToClient(AccountPacket.TYPE, AccountPacket.CODEC, (msg, ctx) -> clientAccount(msg));

        QQMusicBox.LOG.info("[QQMusic] channel {} registered (protocol {})", NAME, QQMusicBox.PROTOCOL);
    }

    // ------------------------------------------------------------------ client dispatch
    // These methods live in the common class because the dedicated server also registers the
    // client-bound payloads (it needs their codecs to send them). The client implementation is
    // only referenced inside the dist guard, so it is never loaded on a dedicated server.

    private static void clientState(StatePacket msg) {
        if (FMLEnvironment.dist == Dist.CLIENT) com.qqmusicbox.client.ClientMusic.onState(msg);
    }

    private static void clientChunk(AudioChunkPacket msg) {
        if (FMLEnvironment.dist == Dist.CLIENT) com.qqmusicbox.client.ClientMusic.onChunk(msg);
    }

    private static void clientQr(QrPacket msg) {
        if (FMLEnvironment.dist == Dist.CLIENT) com.qqmusicbox.client.ClientMusic.onQr(msg);
    }

    private static void clientVolume(VolumePacket msg) {
        if (FMLEnvironment.dist == Dist.CLIENT) com.qqmusicbox.client.ClientMusic.onVolume(msg);
    }

    private static void clientLyrics(LyricsPacket msg) {
        if (FMLEnvironment.dist == Dist.CLIENT) com.qqmusicbox.client.ClientMusic.onLyrics(msg);
    }

    private static void clientList(ListPacket msg) {
        if (FMLEnvironment.dist == Dist.CLIENT) com.qqmusicbox.client.ClientMusic.onList(msg);
    }

    private static void clientAccount(AccountPacket msg) {
        if (FMLEnvironment.dist == Dist.CLIENT) com.qqmusicbox.client.ClientMusic.onAccount(msg);
    }

    // ------------------------------------------------------------------ sending

    public static void toAll(CustomPacketPayload packet) {
        // optional payload: only clients that negotiated the channel may receive it
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            toPlayer(player, packet);
        }
    }

    public static void toPlayer(ServerPlayer player, CustomPacketPayload packet) {
        if (player == null) return;
        if (!NetworkRegistry.hasChannel(player.connection, packet.type().id())) return;
        try {
            PacketDistributor.sendToPlayer(player, packet);
        } catch (Exception e) {
            QQMusicBox.LOG.debug("[QQMusic] 发送数据包失败: {}", e.toString());
        }
    }

    public static void toServer(CustomPacketPayload packet) {
        PacketDistributor.sendToServer(packet);
    }

    // ================================================================== packets

    /**
     * Client -> server: "add the n-th row of the list I am looking at".
     * <p>
     * Sending this instead of a chat command matters: the vanilla server kicks players that send
     * commands too fast ("滥发消息"), while custom packets are not throttled.
     */
    public static final class PickPacket implements CustomPacketPayload {
        public static final Type<PickPacket> TYPE = new Type<>(id("pick"));
        public static final StreamCodec<FriendlyByteBuf, PickPacket> CODEC =
                CustomPacketPayload.codec(PickPacket::write, PickPacket::new);

        public final int index;
        public final boolean playNow;

        public PickPacket(int index, boolean playNow) {
            this.index = index;
            this.playNow = playNow;
        }

        public PickPacket(FriendlyByteBuf buf) {
            this.index = buf.readVarInt();
            this.playNow = buf.readBoolean();
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeVarInt(index);
            buf.writeBoolean(playNow);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Server -> client playback state.
     * <ul>
     *   <li>action 0: stop everything</li>
     *   <li>action 1: play {@code mid} from {@code elapsedMs}</li>
     *   <li>action 2: buffering / status text (title holds the text)</li>
     * </ul>
     */
    public static final class StatePacket implements CustomPacketPayload {
        public static final Type<StatePacket> TYPE = new Type<>(id("state"));
        public static final StreamCodec<FriendlyByteBuf, StatePacket> CODEC =
                CustomPacketPayload.codec(StatePacket::write, StatePacket::new);

        public final byte action;
        public final String mid;
        public final String title;
        public final String artist;
        public final String album;
        public final int durationMs;
        public final int elapsedMs;
        public final int totalBytes;

        public StatePacket(byte action, String mid, String title, String artist, String album,
                           int durationMs, int elapsedMs, int totalBytes) {
            this.action = action;
            this.mid = mid;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.durationMs = durationMs;
            this.elapsedMs = elapsedMs;
            this.totalBytes = totalBytes;
        }

        public StatePacket(FriendlyByteBuf buf) {
            this.action = buf.readByte();
            this.mid = buf.readUtf(64);
            this.title = buf.readUtf(512);
            this.artist = buf.readUtf(512);
            this.album = buf.readUtf(512);
            this.durationMs = buf.readVarInt();
            this.elapsedMs = buf.readVarInt();
            this.totalBytes = buf.readVarInt();
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeByte(action);
            buf.writeUtf(mid, 64);
            buf.writeUtf(title, 512);
            buf.writeUtf(artist, 512);
            buf.writeUtf(album, 512);
            buf.writeVarInt(durationMs);
            buf.writeVarInt(elapsedMs);
            buf.writeVarInt(totalBytes);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static StatePacket stop() {
            return new StatePacket((byte) 0, "", "", "", "", 0, 0, 0);
        }

        public static StatePacket buffering(String text) {
            return new StatePacket((byte) 2, "", text, "", "", 0, 0, 0);
        }
    }

    /** Server -> client: one slice of the encoded audio file. */
    public static final class AudioChunkPacket implements CustomPacketPayload {
        public static final Type<AudioChunkPacket> TYPE = new Type<>(id("audio_chunk"));
        public static final StreamCodec<FriendlyByteBuf, AudioChunkPacket> CODEC =
                CustomPacketPayload.codec(AudioChunkPacket::write, AudioChunkPacket::new);

        public final String mid;
        public final int offset;
        public final int totalBytes;
        public final byte[] data;

        public AudioChunkPacket(String mid, int offset, int totalBytes, byte[] data) {
            this.mid = mid;
            this.offset = offset;
            this.totalBytes = totalBytes;
            this.data = data;
        }

        public AudioChunkPacket(FriendlyByteBuf buf) {
            this.mid = buf.readUtf(64);
            this.offset = buf.readVarInt();
            this.totalBytes = buf.readVarInt();
            this.data = buf.readByteArray(MAX_CHUNK);
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUtf(mid, 64);
            buf.writeVarInt(offset);
            buf.writeVarInt(totalBytes);
            buf.writeByteArray(data);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server -> client: QR code image / login progress. state 0 show, 1 done, 2 failed. */
    public static final class QrPacket implements CustomPacketPayload {
        public static final Type<QrPacket> TYPE = new Type<>(id("qr"));
        public static final StreamCodec<FriendlyByteBuf, QrPacket> CODEC =
                CustomPacketPayload.codec(QrPacket::write, QrPacket::new);

        public final byte state;
        public final String text;
        public final byte[] png;

        public QrPacket(byte state, String text, byte[] png) {
            this.state = state;
            this.text = text;
            this.png = png;
        }

        public QrPacket(FriendlyByteBuf buf) {
            this.state = buf.readByte();
            this.text = buf.readUtf(512);
            this.png = buf.readByteArray(65536);
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeByte(state);
            buf.writeUtf(text, 512);
            buf.writeByteArray(png);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server -> client: global volume (0-100). */
    public static final class VolumePacket implements CustomPacketPayload {
        public static final Type<VolumePacket> TYPE = new Type<>(id("volume"));
        public static final StreamCodec<FriendlyByteBuf, VolumePacket> CODEC =
                CustomPacketPayload.codec(VolumePacket::write, VolumePacket::new);

        public final int percent;

        public VolumePacket(int percent) {
            this.percent = percent;
        }

        public VolumePacket(FriendlyByteBuf buf) {
            this.percent = buf.readVarInt();
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeVarInt(percent);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server -> client: lyrics of the track that is about to play (empty strings = none). */
    public static final class LyricsPacket implements CustomPacketPayload {
        public static final Type<LyricsPacket> TYPE = new Type<>(id("lyrics"));
        public static final StreamCodec<FriendlyByteBuf, LyricsPacket> CODEC =
                CustomPacketPayload.codec(LyricsPacket::write, LyricsPacket::new);

        public final String mid;
        public final String lrc;
        public final String trans;

        public LyricsPacket(String mid, String lrc, String trans) {
            this.mid = mid;
            this.lrc = lrc == null ? "" : lrc;
            this.trans = trans == null ? "" : trans;
        }

        public LyricsPacket(FriendlyByteBuf buf) {
            this.mid = buf.readUtf(64);
            this.lrc = buf.readUtf(1 << 18);
            this.trans = buf.readUtf(1 << 18);
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUtf(mid, 64);
            buf.writeUtf(lrc, 1 << 18);
            buf.writeUtf(trans, 1 << 18);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server -> client: which QQ Music account the server is currently logged in with. */
    public static final class AccountPacket implements CustomPacketPayload {
        public static final Type<AccountPacket> TYPE = new Type<>(id("account"));
        public static final StreamCodec<FriendlyByteBuf, AccountPacket> CODEC =
                CustomPacketPayload.codec(AccountPacket::write, AccountPacket::new);

        public final boolean loggedIn;
        public final String nickname;
        public final String uin;

        public AccountPacket(boolean loggedIn, String nickname, String uin) {
            this.loggedIn = loggedIn;
            this.nickname = nickname == null ? "" : nickname;
            this.uin = uin == null ? "" : uin;
        }

        public AccountPacket(FriendlyByteBuf buf) {
            this.loggedIn = buf.readBoolean();
            this.nickname = buf.readUtf(128);
            this.uin = buf.readUtf(32);
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeBoolean(loggedIn);
            buf.writeUtf(nickname, 128);
            buf.writeUtf(uin, 32);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server -> client: a browsable list (songs / playlists / albums) for the in-game GUI. */
    public static final class ListPacket implements CustomPacketPayload {
        public static final Type<ListPacket> TYPE = new Type<>(id("list"));
        public static final StreamCodec<FriendlyByteBuf, ListPacket> CODEC =
                CustomPacketPayload.codec(ListPacket::write, ListPacket::new);

        public final String title;
        public final String[] labels;
        public final String[] subs;
        public final String[] commands;

        public ListPacket(String title, String[] labels, String[] subs, String[] commands) {
            this.title = title;
            this.labels = labels;
            this.subs = subs;
            this.commands = commands;
        }

        public ListPacket(FriendlyByteBuf buf) {
            this.title = buf.readUtf(256);
            int n = Math.max(0, Math.min(200, buf.readVarInt()));
            this.labels = new String[n];
            this.subs = new String[n];
            this.commands = new String[n];
            for (int i = 0; i < n; i++) {
                labels[i] = buf.readUtf(256);
                subs[i] = buf.readUtf(256);
                commands[i] = buf.readUtf(256);
            }
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUtf(title, 256);
            int n = labels == null ? 0 : labels.length;
            buf.writeVarInt(n);
            for (int i = 0; i < n; i++) {
                buf.writeUtf(labels[i], 256);
                buf.writeUtf(subs[i], 256);
                buf.writeUtf(commands[i], 256);
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public int size() {
            return labels == null ? 0 : labels.length;
        }
    }

    /** Client -> server: please send this slice of the current track. */
    public static final class AudioReqPacket implements CustomPacketPayload {
        public static final Type<AudioReqPacket> TYPE = new Type<>(id("audio_req"));
        public static final StreamCodec<FriendlyByteBuf, AudioReqPacket> CODEC =
                CustomPacketPayload.codec(AudioReqPacket::write, AudioReqPacket::new);

        public final String mid;
        public final int offset;
        public final int length;

        public AudioReqPacket(String mid, int offset, int length) {
            this.mid = mid;
            this.offset = offset;
            this.length = length;
        }

        public AudioReqPacket(FriendlyByteBuf buf) {
            this.mid = buf.readUtf(64);
            this.offset = buf.readVarInt();
            this.length = buf.readVarInt();
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUtf(mid, 64);
            buf.writeVarInt(offset);
            buf.writeVarInt(length);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
