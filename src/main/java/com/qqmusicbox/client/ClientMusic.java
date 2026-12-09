package com.qqmusicbox.client;

import com.qqmusicbox.ClientConfig;
import com.qqmusicbox.QQMusicBox;
import com.qqmusicbox.net.Msg;
import net.minecraft.client.Minecraft;

/**
 * Client side mirror of the server playback state: keeps the audio buffer filled, drives the local
 * decoder / effect chain, and holds the lyrics that come with each track.
 */
public final class ClientMusic {

    private static final int CHUNK = 24 * 1024;
    private static final int WINDOW = 3;

    public static final Mp3Player PLAYER = new Mp3Player();

    private static volatile String mid = "";
    private static volatile String title = "";
    private static volatile String artist = "";
    private static volatile String album = "";
    private static volatile int durationMs;
    private static volatile int totalBytes;
    private static volatile int startAtMs;
    private static volatile long startedWallClock;
    private static volatile boolean playing;
    private static volatile int serverVolume = 100;
    private static volatile String status = "";
    private static volatile long statusUntil;

    private static volatile GrowingAudio audio;
    private static volatile String fetchMid = "";
    private static Thread fetcher;

    private static volatile Lyrics lyrics = Lyrics.EMPTY;

    private ClientMusic() {
    }

    // ================================================================== incoming packets

    public static void onState(Msg.StatePacket p) {
        switch (p.action) {
            case 1:
                begin(p);
                break;
            case 0:
                playing = false;
                status = "";
                PLAYER.stop();
                break;
            default:
                status = p.title;
                statusUntil = System.currentTimeMillis() + 6000L;
                break;
        }
    }

    private static void begin(Msg.StatePacket p) {
        if (p.totalBytes <= 0) return;
        boolean sameTrack = p.mid.equals(mid) && audio != null && audio.total() == p.totalBytes;
        if (!p.mid.equals(mid)) {
            lyrics = Lyrics.EMPTY;
        }
        mid = p.mid;
        title = p.title;
        artist = p.artist;
        album = p.album;
        durationMs = p.durationMs;
        totalBytes = p.totalBytes;
        startAtMs = p.elapsedMs;
        startedWallClock = System.currentTimeMillis() - p.elapsedMs;
        status = "";
        playing = true;

        if (!sameTrack) {
            startFetch(p.mid, p.totalBytes);
        }
        applyGain();
        PLAYER.start(audio, startedWallClock, title + " - " + artist);
    }

    public static void onChunk(Msg.AudioChunkPacket p) {
        GrowingAudio a = audio;
        if (a == null || !p.mid.equals(fetchMid)) return;
        if (p.data.length > 0) {
            a.write(p.offset, p.data);
        }
    }

    public static void onVolume(Msg.VolumePacket p) {
        serverVolume = Math.max(0, Math.min(100, p.percent));
        applyGain();
    }

    public static void onLyrics(Msg.LyricsPacket p) {
        if (p.mid.equals(mid) || mid.isEmpty()) {
            lyrics = Lyrics.parse(p.lrc, p.trans);
        }
    }

    /** A browsable list arrived: reuse the open list screen or open a new one. */
    public static void onList(Msg.ListPacket p) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof ListScreen list) {
            list.update(p);
        } else {
            mc.setScreen(new ListScreen(p));
        }
    }

    private static volatile boolean loggedIn;
    private static volatile String accountName = "";
    private static volatile String accountUin = "";

    public static void onAccount(Msg.AccountPacket p) {
        loggedIn = p.loggedIn;
        accountName = p.nickname;
        accountUin = p.uin;
    }

    public static boolean loggedIn() {
        return loggedIn;
    }

    /** One line describing the server account, for the GUI headers. */
    public static String accountLine() {
        if (!loggedIn) return "账号：未登录（点「扫码登录」）";
        String name = accountName.isEmpty() ? "QQ音乐" : accountName;
        return "账号：" + name + (accountUin.isEmpty() ? "" : "（" + accountUin + "）");
    }

    public static void onQr(Msg.QrPacket p) {
        Minecraft mc = Minecraft.getInstance();
        if (p.state == 0) {
            if (mc.screen instanceof QrScreen qr) {
                if (p.png.length > 0) {
                    qr.setImage(p.png);
                }
                qr.setText(p.text);
            } else if (p.png.length > 0) {
                mc.setScreen(new QrScreen(p.png, p.text));
            }
        } else if (mc.screen instanceof QrScreen) {
            mc.setScreen(null);
        }
    }

    // ================================================================== fetching

    private static void startFetch(String trackMid, int total) {
        stopFetch();
        audio = new GrowingAudio(total);
        fetchMid = trackMid;
        GrowingAudio target = audio;
        Thread t = new Thread(() -> fetchLoop(trackMid, total, target), "QQMusic-Fetch");
        t.setDaemon(true);
        fetcher = t;
        t.start();
    }

    private static void fetchLoop(String trackMid, int total, GrowingAudio target) {
        int sent = 0;
        while (target == audio && !target.complete() && !target.isClosed()) {
            if (Msg.channel() == null) {
                sleep(200L);
                continue;
            }
            int ahead = total - sent;
            while (ahead > 0 && sent < target.length() + WINDOW * CHUNK) {
                int len = Math.min(CHUNK, total - sent);
                try {
                    Msg.channel().sendToServer(new Msg.AudioReqPacket(trackMid, sent, len));
                } catch (Exception e) {
                    QQMusicBox.LOG.debug("[QQMusic] 请求音频失败: {}", e.toString());
                }
                sent += len;
                ahead = total - sent;
            }
            sleep(20L);
        }
        QQMusicBox.LOG.debug("[QQMusic] 音频已接收完成: {} ({} bytes)", trackMid, target.length());
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void stopFetch() {
        GrowingAudio old = audio;
        if (old != null) old.close();
        audio = null;
        fetchMid = "";
        Thread t = fetcher;
        fetcher = null;
        if (t != null) t.interrupt();
    }

    // ================================================================== controls

    public static void applyGain() {
        ClientConfig cfg = ClientConfig.get();
        float personal = cfg.muted ? 0f : cfg.volume / 100f;
        float server = serverVolume / 100f;
        PLAYER.setGain(personal * server);
    }

    /** re-read the effect settings (called from the settings screens) */
    public static void refreshFx() {
        PLAYER.applyConfig();
    }

    public static void toggleMute() {
        ClientConfig cfg = ClientConfig.get();
        cfg.muted = !cfg.muted;
        cfg.save();
        applyGain();
    }

    public static void setVolume(int percent) {
        ClientConfig cfg = ClientConfig.get();
        cfg.volume = Math.max(0, Math.min(100, percent));
        cfg.save();
        applyGain();
    }

    public static int volume() {
        return ClientConfig.get().volume;
    }

    public static boolean muted() {
        return ClientConfig.get().muted;
    }

    public static void stopAll() {
        playing = false;
        PLAYER.stop();
        stopFetch();
        lyrics = Lyrics.EMPTY;
    }

    // ================================================================== state

    public static boolean isPlaying() {
        return playing;
    }

    public static String title() {
        return title;
    }

    public static String artist() {
        return artist;
    }

    public static String album() {
        return album;
    }

    public static String mid() {
        return mid;
    }

    public static int durationMs() {
        return durationMs;
    }

    public static int positionMs() {
        if (!playing) return startAtMs;
        long pos = System.currentTimeMillis() - startedWallClock;
        if (durationMs > 0 && pos > durationMs) pos = durationMs;
        return (int) Math.max(0, pos);
    }

    public static int buffered() {
        GrowingAudio a = audio;
        return a == null ? 0 : a.length();
    }

    public static int totalBytes() {
        return totalBytes;
    }

    public static Lyrics lyrics() {
        return lyrics;
    }

    public static String statusText() {
        if (status.isEmpty()) return "";
        if (System.currentTimeMillis() > statusUntil) {
            status = "";
            return "";
        }
        return status;
    }

    public static int serverVolume() {
        return serverVolume;
    }
}
