package com.qqmusicbox.net;

import com.qqmusicbox.QQMusicBox;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import net.minecraft.server.level.ServerPlayer;

/**
 * All custom packets of the mod.
 * <p>
 * Both directions travel over the normal Minecraft connection, so nothing has to be
 * forwarded or opened on the server.
 */
public final class Msg {

    public static final ResourceLocation NAME = new ResourceLocation(QQMusicBox.MODID, "main");
    /** upper bound for one audio chunk (the client asks for less than this) */
    public static final int MAX_CHUNK = 32768;
    private static SimpleChannel channel;

    private Msg() {
    }

    public static SimpleChannel channel() {
        return channel;
    }

    public static void register() {
        SimpleChannel ch = NetworkRegistry.newSimpleChannel(NAME,
                () -> QQMusicBox.PROTOCOL,
                version -> version.equals(QQMusicBox.PROTOCOL) || version.isEmpty(),
                version -> version.equals(QQMusicBox.PROTOCOL) || version.isEmpty());

        // ---------------------------------------------------------- client -> server
        ch.messageBuilder(AudioReqPacket.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder(AudioReqPacket::write)
                .decoder(AudioReqPacket::new)
                .consumerMainThread((msg, ctx) -> com.qqmusicbox.server.MusicServer.onAudioRequest(msg, ctx.get().getSender()))
                .add();

        ch.messageBuilder(PickPacket.class, 1, NetworkDirection.PLAY_TO_SERVER)
                .encoder(PickPacket::write)
                .decoder(PickPacket::new)
                .consumerMainThread((msg, ctx) -> com.qqmusicbox.server.MusicServer.onPick(msg, ctx.get().getSender()))
                .add();

        // ---------------------------------------------------------- server -> client
        ch.messageBuilder(StatePacket.class, 10, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(StatePacket::write)
                .decoder(StatePacket::new)
                .consumerMainThread((msg, ctx) -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> () -> com.qqmusicbox.client.ClientMusic.onState(msg)))
                .add();

        ch.messageBuilder(AudioChunkPacket.class, 11, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(AudioChunkPacket::write)
                .decoder(AudioChunkPacket::new)
                .consumerMainThread((msg, ctx) -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> () -> com.qqmusicbox.client.ClientMusic.onChunk(msg)))
                .add();

        ch.messageBuilder(QrPacket.class, 12, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(QrPacket::write)
                .decoder(QrPacket::new)
                .consumerMainThread((msg, ctx) -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> () -> com.qqmusicbox.client.ClientMusic.onQr(msg)))
                .add();

        ch.messageBuilder(VolumePacket.class, 13, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(VolumePacket::write)
                .decoder(VolumePacket::new)
                .consumerMainThread((msg, ctx) -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> () -> com.qqmusicbox.client.ClientMusic.onVolume(msg)))
                .add();

        ch.messageBuilder(LyricsPacket.class, 14, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(LyricsPacket::write)
                .decoder(LyricsPacket::new)
                .consumerMainThread((msg, ctx) -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> () -> com.qqmusicbox.client.ClientMusic.onLyrics(msg)))
                .add();

        ch.messageBuilder(ListPacket.class, 15, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ListPacket::write)
                .decoder(ListPacket::new)
                .consumerMainThread((msg, ctx) -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> () -> com.qqmusicbox.client.ClientMusic.onList(msg)))
                .add();

        ch.messageBuilder(AccountPacket.class, 16, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(AccountPacket::write)
                .decoder(AccountPacket::new)
                .consumerMainThread((msg, ctx) -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> () -> com.qqmusicbox.client.ClientMusic.onAccount(msg)))
                .add();

        channel = ch;
        QQMusicBox.LOG.info("[QQMusic] channel {} registered (protocol {})", NAME, QQMusicBox.PROTOCOL);
    }

    public static void toAll(Object packet) {
        SimpleChannel ch = channel;
        if (ch == null) return;
        try {
            ch.send(PacketDistributor.ALL.noArg(), packet);
        } catch (Exception e) {
            QQMusicBox.LOG.debug("[QQMusic] 广播数据包失败: {}", e.toString());
        }
    }

    public static void toPlayer(ServerPlayer player, Object packet) {
        SimpleChannel ch = channel;
        if (ch == null || player == null) return;
        try {
            ch.send(PacketDistributor.PLAYER.with(() -> player), packet);
        } catch (Exception e) {
            QQMusicBox.LOG.debug("[QQMusic] 发送数据包失败: {}", e.toString());
        }
    }

    // ================================================================== packets

    /**
     * Client -> server: "add the n-th row of the list I am looking at".
     * <p>
     * Sending this instead of a chat command matters: the vanilla server kicks players that send
     * commands too fast ("滥发消息"), while custom packets are not throttled.
     */
    public static final class PickPacket {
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
    }

    /**
     * Server -> client playback state.
     * <ul>
     *   <li>action 0: stop everything</li>
     *   <li>action 1: play {@code mid} from {@code elapsedMs}</li>
     *   <li>action 2: buffering / status text (title holds the text)</li>
     * </ul>
     */
    public static final class StatePacket {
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

        public static StatePacket stop() {
            return new StatePacket((byte) 0, "", "", "", "", 0, 0, 0);
        }

        public static StatePacket buffering(String text) {
            return new StatePacket((byte) 2, "", text, "", "", 0, 0, 0);
        }
    }

    /** Server -> client: one slice of the encoded audio file. */
    public static final class AudioChunkPacket {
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
    }

    /** Server -> client: QR code image / login progress. state 0 show, 1 done, 2 failed. */
    public static final class QrPacket {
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
    }

    /** Server -> client: global volume (0-100). */
    public static final class VolumePacket {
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
    }

    /** Server -> client: lyrics of the track that is about to play (empty strings = none). */
    public static final class LyricsPacket {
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
    }

    /** Server -> client: which QQ Music account the server is currently logged in with. */
    public static final class AccountPacket {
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
    }

    /** Server -> client: a browsable list (songs / playlists / albums) for the in-game GUI. */
    public static final class ListPacket {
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

        public int size() {
            return labels == null ? 0 : labels.length;
        }
    }

    /** Client -> server: please send this slice of the current track. */
    public static final class AudioReqPacket {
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
    }
}
