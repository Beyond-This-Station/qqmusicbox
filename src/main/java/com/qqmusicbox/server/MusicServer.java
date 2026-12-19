package com.qqmusicbox.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.qqmusicbox.QQMusicBox;
import com.qqmusicbox.ServerConfig;
import com.qqmusicbox.net.Msg;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * Server side brain of the mod: one QQ Music session, one queue, one playback position.
 * <p>
 * The audio file is fetched and cached on the server, then handed to every client in
 * {@link Msg.AudioChunkPacket} slices on request — over the normal game connection (TCP), so the
 * clients stay in sync and the QQ Music cookie never leaves the server.
 */
public final class MusicServer {

    public static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int CHUNK = 24 * 1024;

    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "QQMusic-IO");
        t.setDaemon(true);
        return t;
    });

    private static volatile MinecraftServer server;
    private static final Map<String, String> COOKIES = new LinkedHashMap<>();
    private static volatile String nickname = "";
    private static volatile boolean loggingIn;
    private static final AtomicBoolean STARTING = new AtomicBoolean();

    private static final Deque<QqApi.Song> QUEUE = new ConcurrentLinkedDeque<>();
    private static volatile Current current;
    private static volatile int volume = 100;
    private static final Map<UUID, List<QqApi.Song>> LAST_SEARCH = new ConcurrentHashMap<>();

    private MusicServer() {
    }

    public static Path dir() {
        return FMLPaths.CONFIGDIR.get().resolve("qqmusicbox");
    }

    public static Path cacheDir() {
        return dir().resolve("cache");
    }

    private static Path sessionFile() {
        return dir().resolve("session.json");
    }

    // ================================================================== lifecycle

    public static synchronized void init(MinecraftServer srv) {
        server = srv;
        volume = Math.max(0, Math.min(100, ServerConfig.get().volume));
        loadSession();
        try {
            Files.createDirectories(cacheDir());
        } catch (IOException e) {
            QQMusicBox.LOG.warn("[QQMusic] 无法创建缓存目录: {}", e.toString());
        }
        pruneCache();
        QQMusicBox.LOG.info("[QQMusic] 服务端就绪，账号={}，缓存目录={}",
                nickname.isEmpty() ? "(未登录)" : nickname, cacheDir());
        if (System.getProperty("qqmusic.selftest") != null) {
            IO.submit(MusicServer::selfTest);
        }
        if (System.getProperty("qqmusic.appqr") != null) {
            IO.submit(MusicServer::appQrSelfCheck);
        }
    }

    /** Diagnostic: opens an App-scan channel at boot so CONNACK/SUBACK show up in the log. */
    private static void appQrSelfCheck() {
        AppLogin.Session session = null;
        try {
            String guid = QqApi.stableGuid("probe:" + System.currentTimeMillis());
            AppLogin.Qr qr = AppLogin.createQr(guid);
            QQMusicBox.LOG.info("[QQMusic] 自检二维码 id={}… png={}B", qr.id.substring(0, 8), qr.png.length);
            session = AppLogin.openSession(qr.id);
            long deadline = System.currentTimeMillis() + 120_000L;
            while (System.currentTimeMillis() < deadline && (session.code == 801 || session.code == 802)) {
                Thread.sleep(1000L);
            }
            QQMusicBox.LOG.info("[QQMusic] 自检结束 state={} msg={}", session.code, session.message);
        } catch (Exception e) {
            QQMusicBox.LOG.warn("[QQMusic] 自检失败", e);
        } finally {
            if (session != null) session.close();
        }
    }

    public static synchronized void shutdown() {
        QUEUE.clear();
        current = null;
        server = null;
    }

    public static void onTick() {
        Current c = current;
        if (c != null && !c.paused) {
            if (c.elapsedMs() > c.durationMs() + 1500L) {
                if (ServerConfig.get().autoNext) {
                    next(null);
                } else {
                    stop(null);
                }
            }
        }
    }

    public static void onPlayerJoin(ServerPlayer player) {
        Msg.toPlayer(player, new Msg.VolumePacket(volume));
        toPlayer(player, accountPacket());
        Current c = current;
        if (c != null && !c.paused) {
            Msg.toPlayer(player, statePacket(c, true));
        }
        if (System.getProperty("qqmusic.guitest") != null && loggedIn()) {
            showFavorites(player, 50);
        }
    }

    /** Tells the clients which account is logged in, so the GUI can show it. */
    private static Msg.AccountPacket accountPacket() {
        String uin = QqApi.digitsOnly(cookies().getOrDefault("uin", "0"));
        return new Msg.AccountPacket(loggedIn(), nickname, "0".equals(uin) ? "" : uin);
    }

    private static void broadcastAccount() {
        Msg.AccountPacket p = accountPacket();
        srvExecute(() -> Msg.toAll(p));
    }

    // ================================================================== selftest

    private static void selfTest() {
        try {
            long t0 = System.currentTimeMillis();
            List<QqApi.Song> songs = QqApi.search("晴天", 5, cookies());
            QQMusicBox.LOG.info("[SELFTEST] 搜索成功 {} ms，{} 条结果", System.currentTimeMillis() - t0, songs.size());
            for (QqApi.Song s : songs) {
                QQMusicBox.LOG.info("[SELFTEST]   {} - {} [{}s] mid={}", s.title, s.artist, s.durationSec, s.mid);
            }
            if (!songs.isEmpty()) {
                QqApi.PlayUrl url = QqApi.songUrl(songs.get(0).mid, cookies(), "128");
                QQMusicBox.LOG.info("[SELFTEST] 取流 -> {}", url == null ? "(null，未登录时属正常)" : url.url);
                QqApi.LyricsData lyr = QqApi.lyrics(songs.get(0).mid, cookies());
                QQMusicBox.LOG.info("[SELFTEST] 歌词 -> lrc={} trans={}",
                        lyr.lrc.length(), lyr.trans.length());
            }
            QQMusicBox.LOG.info("[SELFTEST] 登录状态={}", loggedIn() ? "已登录" : "未登录");
            if (loggedIn()) {
                List<QqApi.Playlist> lists = QqApi.playlists(cookies());
                QQMusicBox.LOG.info("[SELFTEST] 歌单 {} 个", lists.size());
                for (QqApi.Playlist p : lists) {
                    QQMusicBox.LOG.info("[SELFTEST]   {}  tid={}  {} 首", p.name, p.tid, p.songNum);
                }
                if (!lists.isEmpty()) {
                    List<QqApi.Song> favSongs = QqApi.playlistSongs(lists.get(0).tid, 3, cookies());
                    QQMusicBox.LOG.info("[SELFTEST] 歌单「{}」前 3 首：", lists.get(0).name);
                    for (QqApi.Song s : favSongs) {
                        QQMusicBox.LOG.info("[SELFTEST]   {} - {} [{}s]", s.title, s.artist, s.durationSec);
                    }
                }
                List<QqApi.Album> albums = QqApi.albums("叶惠美", cookies());
                QQMusicBox.LOG.info("[SELFTEST] 专辑搜索 {} 个", albums.size());
                if (!albums.isEmpty()) {
                    List<QqApi.Song> albumSongs = QqApi.albumSongs(albums.get(0).mid, 5, cookies());
                    QQMusicBox.LOG.info("[SELFTEST] 专辑「{}」取到 {} 首：", albums.get(0).name, albumSongs.size());
                    for (QqApi.Song s : albumSongs) {
                        QQMusicBox.LOG.info("[SELFTEST]   {} - {} id={}", s.title, s.artist, s.id);
                    }
                }
            }
        } catch (Exception e) {
            QQMusicBox.LOG.error("[SELFTEST] 失败", e);
        }
    }

    // ================================================================== session

    public static boolean loggedIn() {
        synchronized (COOKIES) {
            return COOKIES.containsKey("qm_keyst") || COOKIES.containsKey("qqmusic_key");
        }
    }

    public static String nickname() {
        return nickname;
    }

    public static Map<String, String> cookies() {
        synchronized (COOKIES) {
            return new LinkedHashMap<>(COOKIES);
        }
    }

    private static void setSession(Map<String, String> cookies, String nick) {
        synchronized (COOKIES) {
            COOKIES.clear();
            COOKIES.putAll(cookies);
        }
        if (nick != null && !nick.isEmpty()) {
            nickname = nick;
        }
        saveSession();
        broadcastAccount();
    }

    public static void logout() {
        synchronized (COOKIES) {
            COOKIES.clear();
        }
        nickname = "";
        saveSession();
        broadcastAccount();
        stop(null);
    }

    private static void loadSession() {
        Path p = sessionFile();
        if (!Files.isRegularFile(p)) return;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
            nickname = o.has("nickname") ? o.get("nickname").getAsString() : "";
            if (o.has("cookies") && o.get("cookies").isJsonObject()) {
                JsonObject c = o.getAsJsonObject("cookies");
                synchronized (COOKIES) {
                    COOKIES.clear();
                    for (String k : c.keySet()) {
                        COOKIES.put(k, c.get(k).getAsString());
                    }
                }
            }
            QQMusicBox.LOG.info("[QQMusic] 已加载登录态: {}", nickname.isEmpty() ? "(未知账号)" : nickname);
        } catch (Exception e) {
            QQMusicBox.LOG.warn("[QQMusic] 读取 session.json 失败: {}", e.toString());
        }
    }

    private static void saveSession() {
        JsonObject o = new JsonObject();
        o.addProperty("nickname", nickname);
        JsonObject c = new JsonObject();
        synchronized (COOKIES) {
            for (Map.Entry<String, String> e : COOKIES.entrySet()) {
                c.addProperty(e.getKey(), e.getValue());
            }
        }
        o.add("cookies", c);
        try {
            Files.createDirectories(dir());
            Files.writeString(sessionFile(), GSON.toJson(o), StandardCharsets.UTF_8);
        } catch (IOException e) {
            QQMusicBox.LOG.warn("[QQMusic] 保存 session.json 失败: {}", e.toString());
        }
    }

    // ================================================================== login

    /** WeChat web-QR login — the correct path for WeChat-created QQ Music accounts. */
    public static void beginWxLogin(ServerPlayer player) {
        if (loggingIn) {
            message(player, "已有一次登录在进行中，请先完成或等它超时", ChatFormatting.YELLOW);
            return;
        }
        loggingIn = true;
        message(player, "正在获取微信登录二维码…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                WxLogin.Qr qr = WxLogin.createQr();
                QQMusicBox.LOG.info("[QQMusic] 微信二维码已创建 uuid={}… png={}B", qr.uuid.substring(0, 6), qr.png.length);
                toPlayer(player, new Msg.QrPacket((byte) 0,
                        "用手机微信扫一扫（不是 QQ），扫完在微信里点确认", qr.png));
                long deadline = System.currentTimeMillis() + 240_000L;
                boolean scanned = false;
                int last = 0;
                while (System.currentTimeMillis() < deadline) {
                    Thread.sleep(1500L);
                    WxLogin.Poll poll = WxLogin.poll(qr.uuid);
                    if (poll.code != last) {
                        last = poll.code;
                        QQMusicBox.LOG.info("[QQMusic] 微信扫码状态: {}", poll.code);
                    }
                    if (poll.code == 408) continue;
                    if (poll.code == 404) {
                        if (!scanned) {
                            scanned = true;
                            toPlayer(player, new Msg.QrPacket((byte) 0, "已扫码，请在微信里点「确认登录」", new byte[0]));
                        }
                        continue;
                    }
                    if (poll.code == 405 && !poll.wxCode.isEmpty()) {
                        message(player, "正在换取音乐凭证…", ChatFormatting.GRAY);
                        Map<String, String> cookies = WxLogin.exchange(poll.wxCode);
                        if (cookies == null) {
                            toPlayer(player, new Msg.QrPacket((byte) 2, "微信授权成功但换票失败，请重试", new byte[0]));
                            return;
                        }
                        nickname = "";
                        setSession(cookies, "");
                        toPlayer(player, new Msg.QrPacket((byte) 1, "登录成功", new byte[0]));
                        broadcast(Component.literal("[QQ音乐] 微信扫码登录成功（uin="
                                + cookies.getOrDefault("uin", "?") + "）").withStyle(ChatFormatting.GREEN));
                        return;
                    }
                    if (poll.code == 403) {
                        toPlayer(player, new Msg.QrPacket((byte) 2, "已在微信里取消登录", new byte[0]));
                        return;
                    }
                    if (poll.code == 402 || poll.code == 400) {
                        toPlayer(player, new Msg.QrPacket((byte) 2, "二维码已过期，请重新扫码", new byte[0]));
                        return;
                    }
                }
                toPlayer(player, new Msg.QrPacket((byte) 2, "二维码已过期，请重新扫码", new byte[0]));
            } catch (Exception e) {
                QQMusicBox.LOG.warn("[QQMusic] 微信扫码登录失败", e);
                toPlayer(player, new Msg.QrPacket((byte) 2, "登录失败：" + shortMessage(e), new byte[0]));
                message(player, "微信扫码登录失败：" + shortMessage(e), ChatFormatting.RED);
            } finally {
                loggingIn = false;
            }
        });
    }

    /** QQ Music App scan login — the only way in for accounts that use WeChat. */
    public static void beginAppLogin(ServerPlayer player) {
        if (loggingIn) {
            message(player, "已有一次登录在进行中，请先完成或等它超时", ChatFormatting.YELLOW);
            return;
        }
        loggingIn = true;
        message(player, "正在创建 QQ 音乐 App 扫码…", ChatFormatting.GRAY);
        IO.submit(() -> {
            AppLogin.Session session = null;
            try {
                String guid = QqApi.stableGuid("app:" + System.currentTimeMillis());
                AppLogin.Qr qr = AppLogin.createQr(guid);
                QQMusicBox.LOG.info("[QQMusic] App 二维码已创建 id={}… png={}B", qr.id.substring(0, 8), qr.png.length);
                toPlayer(player, new Msg.QrPacket((byte) 0,
                        "打开手机 QQ 音乐 → 我的 → 扫一扫（微信登录的号也能扫）", qr.png));
                session = AppLogin.openSession(qr.id);
                QQMusicBox.LOG.info("[QQMusic] 扫码通道已打开，等待手机扫码");
                long deadline = System.currentTimeMillis() + 300_000L;
                boolean scanned = false;
                int lastCode = 0;
                while (System.currentTimeMillis() < deadline && !session.expired()) {
                    Thread.sleep(1000L);
                    if (session.code != lastCode) {
                        lastCode = session.code;
                        QQMusicBox.LOG.info("[QQMusic] App 扫码状态: {} {}", session.code, session.message);
                    }
                    if (session.code == 802 && !scanned) {
                        scanned = true;
                        toPlayer(player, new Msg.QrPacket((byte) 0, "已扫码，请在 App 里点「确认登录」", new byte[0]));
                    }
                    if (session.code == 200) {
                        message(player, "正在换取音乐凭证…", ChatFormatting.GRAY);
                        Map<String, String> cookies = AppLogin.exchange(session, guid);
                        if (cookies == null) {
                            toPlayer(player, new Msg.QrPacket((byte) 2, "扫码成功但换票失败，请重试", new byte[0]));
                            return;
                        }
                        nickname = "";
                        setSession(cookies, "");
                        toPlayer(player, new Msg.QrPacket((byte) 1, "登录成功", new byte[0]));
                        broadcast(Component.literal("[QQ音乐] App 扫码登录成功（uin="
                                + cookies.getOrDefault("uin", "?") + "）").withStyle(ChatFormatting.GREEN));
                        return;
                    }
                    if (session.code == 800 || session.code == 803 || session.code == 500) {
                        toPlayer(player, new Msg.QrPacket((byte) 2, session.message, new byte[0]));
                        return;
                    }
                }
                toPlayer(player, new Msg.QrPacket((byte) 2, "二维码已过期，请重新扫码", new byte[0]));
            } catch (Exception e) {
                QQMusicBox.LOG.warn("[QQMusic] App 扫码登录失败", e);
                toPlayer(player, new Msg.QrPacket((byte) 2, "登录失败：" + shortMessage(e), new byte[0]));
                message(player, "App 扫码登录失败：" + shortMessage(e), ChatFormatting.RED);
            } catch (Throwable t) {
                QQMusicBox.LOG.error("[QQMusic] App 扫码登录异常", t);
                message(player, "App 扫码登录异常：" + t, ChatFormatting.RED);
            } finally {
                if (session != null) session.close();
                loggingIn = false;
            }
        });
    }

    /** Starts a QR login and pushes the code to the player's screen. */
    public static void beginQrLogin(ServerPlayer player) {
        if (loggingIn) {
            message(player, "已有一次登录在进行中，请先完成或等它超时", ChatFormatting.YELLOW);
            return;
        }
        loggingIn = true;
        message(player, "正在获取登录二维码…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                QqApi.Qr qr = QqApi.qrShow();
                String guid = QqApi.stableGuid(qr.qrsig);
                toPlayer(player, new Msg.QrPacket((byte) 0, "打开手机 QQ 扫一扫（微信扫码也可，按提示授权）", qr.png));
                long deadline = System.currentTimeMillis() + 180_000L;
                boolean scanned = false;
                while (System.currentTimeMillis() < deadline) {
                    Thread.sleep(2000L);
                    QqApi.Poll poll = QqApi.qrPoll(qr.qrsig, qr.ptqrtoken);
                    switch (poll.status) {
                        case "waiting":
                            break;
                        case "scanned":
                            if (!scanned) {
                                scanned = true;
                                toPlayer(player, new Msg.QrPacket((byte) 0, "已扫码，请在手机上点「确认登录」", new byte[0]));
                            }
                            break;
                        case "expired":
                        case "refused":
                            toPlayer(player, new Msg.QrPacket((byte) 2, poll.msg, new byte[0]));
                            return;
                        case "success": {
                            message(player, "正在换取音乐凭证…", ChatFormatting.GRAY);
                            Map<String, String> cookies = QqApi.finishLogin(poll.url, Map.of("qrsig", qr.qrsig), guid);
                            setSession(cookies, poll.nickname);
                            toPlayer(player, new Msg.QrPacket((byte) 1,
                                    "登录成功：" + (nickname.isEmpty() ? "QQ音乐" : nickname), new byte[0]));
                            broadcast(Component.literal("[QQ音乐] 已登录："
                                    + (nickname.isEmpty() ? "QQ音乐账号" : nickname)).withStyle(ChatFormatting.GREEN));
                            return;
                        }
                        default:
                            toPlayer(player, new Msg.QrPacket((byte) 2, poll.msg, new byte[0]));
                            return;
                    }
                }
                toPlayer(player, new Msg.QrPacket((byte) 2, "二维码已过期，请重新输入 /qqmusic login", new byte[0]));
            } catch (Exception e) {
                QQMusicBox.LOG.warn("[QQMusic] 扫码登录失败", e);
                toPlayer(player, new Msg.QrPacket((byte) 2, "登录失败：" + shortMessage(e), new byte[0]));
            } finally {
                loggingIn = false;
            }
        });
    }

    /** Cookie based login, for when scanning is not an option. */
    public static void loginWithCookie(ServerPlayer player, String rawCookie) {
        Map<String, String> parsed = QqApi.parseCookieString(rawCookie);
        String uin = QqApi.digitsOnly(parsed.getOrDefault("uin", parsed.getOrDefault("qqmusic_uin", "")));
        String keyst = parsed.getOrDefault("qm_keyst", parsed.getOrDefault("qqmusic_key", ""));
        if ("0".equals(uin) || keyst.isEmpty()) {
            message(player, "Cookie 里需要同时包含 uin 和 qm_keyst", ChatFormatting.RED);
            return;
        }
        parsed.put("uin", uin);
        parsed.put("qqmusic_uin", uin);
        parsed.put("qm_keyst", keyst);
        parsed.put("qqmusic_key", keyst);
        parsed.put("guid", QqApi.stableGuid(uin));
        message(player, "正在验证 Cookie…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                List<QqApi.Song> probe = QqApi.search("周杰伦", 1, parsed);
                if (probe.isEmpty()) {
                    message(player, "Cookie 验证失败：搜不到歌，可能已过期", ChatFormatting.RED);
                    return;
                }
                setSession(parsed, "");
                message(player, "Cookie 登录成功（uin=" + uin + "）", ChatFormatting.GREEN);
                broadcast(Component.literal("[QQ音乐] Cookie 登录成功（uin=" + uin + "）").withStyle(ChatFormatting.GREEN));
            } catch (Exception e) {
                message(player, "Cookie 登录失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    /** Reads the cookie from {@code config/qqmusicbox/cookie.txt} (chat is limited to 256 chars). */
    public static void loginFromFile(ServerPlayer player) {
        Path p = dir().resolve("cookie.txt");
        if (!Files.isRegularFile(p)) {
            message(player, "找不到文件：" + p, ChatFormatting.RED);
            message(player, "把浏览器里复制的整段 Cookie 粘进去保存，再执行一次 /qqmusic login file", ChatFormatting.GRAY);
            return;
        }
        try {
            String text = Files.readString(p, StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) {
                message(player, "cookie.txt 是空的", ChatFormatting.RED);
                return;
            }
            loginWithCookie(player, text);
        } catch (IOException e) {
            message(player, "读取 cookie.txt 失败：" + shortMessage(e), ChatFormatting.RED);
        }
    }

    // ================================================================== search / queue

    public static void search(ServerPlayer player, String keyword) {
        message(player, "正在搜索「" + keyword + "」…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                publishSongs(player, "搜索结果（点击歌名直接播放）：",
                        QqApi.search(keyword, 10, cookies()));
            } catch (Exception e) {
                message(player, "搜索失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    /** Fetches the account's "我喜欢" playlist and prints it as a clickable list. */
    public static void showFavorites(ServerPlayer player, int limit) {
        message(player, "正在读取「我喜欢」…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                List<QqApi.Playlist> lists = QqApi.playlists(cookies());
                QqApi.Playlist fav = null;
                for (QqApi.Playlist p : lists) {
                    if (p.dirId == 201) {
                        fav = p;
                        break;
                    }
                }
                if (fav == null && !lists.isEmpty()) fav = lists.get(0);
                if (fav == null) {
                    message(player, "这个账号没有收藏歌单", ChatFormatting.YELLOW);
                    return;
                }
                List<QqApi.Song> songs = QqApi.playlistSongs(fav.tid, limit, cookies());
                publishSongs(player, "「" + fav.name + "」共 " + fav.songNum + " 首（点击=加入队列，Shift+点击=立即播放）：", songs);
            } catch (Exception e) {
                message(player, "读取收藏失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    /** Lists the account's playlists; each one is clickable. */
    public static void showPlaylists(ServerPlayer player) {
        message(player, "正在读取歌单列表…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                List<QqApi.Playlist> lists = QqApi.playlists(cookies());
                if (lists.isEmpty()) {
                    message(player, "没有歌单", ChatFormatting.YELLOW);
                    return;
                }
                message(player, Component.literal("我的歌单（点击名字列出歌曲）：").withStyle(ChatFormatting.AQUA));
                List<String[]> rows = new ArrayList<>();
                for (QqApi.Playlist p : lists) {
                    Component line = Component.literal(" · ")
                            .withStyle(ChatFormatting.DARK_GRAY)
                            .append(Component.literal(p.name).withStyle(Style.EMPTY
                                    .withColor(ChatFormatting.WHITE)
                                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                                            "/qqmusic lists " + p.tid))
                                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                            Component.literal("点我列出这个歌单的歌")))))
                            .append(Component.literal("  " + p.songNum + " 首").withStyle(ChatFormatting.GRAY));
                    message(player, line);
                    rows.add(new String[]{p.name, p.songNum + " 首", "/qqmusic lists " + p.tid});
                }
                sendList(player, "我的歌单", rows);
            } catch (Exception e) {
                message(player, "读取歌单失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    /** Prints the songs of one playlist by its tid (as handed out by {@link #showPlaylists}). */
    public static void showPlaylist(ServerPlayer player, long tid, int limit) {
        message(player, "正在读取歌单…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                List<QqApi.Song> songs = QqApi.playlistSongs(tid, Math.max(1, Math.min(100, limit)), cookies());
                publishSongs(player, "歌单歌曲（点击歌名播放）：", songs);
            } catch (Exception e) {
                message(player, "读取歌单失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    /** Album search (needs the logged in session). */
    public static void showAlbums(ServerPlayer player, String keyword) {
        message(player, "正在搜专辑「" + keyword + "」…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                List<QqApi.Album> albums = QqApi.albums(keyword, cookies());
                if (albums.isEmpty()) {
                    message(player, "没搜到专辑（专辑搜索需要登录态）", ChatFormatting.YELLOW);
                    return;
                }
                message(player, Component.literal("专辑（点击名字列出歌曲）：").withStyle(ChatFormatting.AQUA));
                List<String[]> rows = new ArrayList<>();
                for (QqApi.Album al : albums) {
                    Component line = Component.literal(" · ").withStyle(ChatFormatting.DARK_GRAY)
                            .append(Component.literal(al.name).withStyle(Style.EMPTY
                                    .withColor(ChatFormatting.WHITE)
                                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                                            "/qqmusic album " + al.mid))
                                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                            Component.literal("点我列出这张专辑")))))
                            .append(Component.literal(" - " + al.singer
                                    + (al.songCount > 0 ? "  " + al.songCount + " 首" : ""))
                                    .withStyle(ChatFormatting.GRAY));
                    message(player, line);
                    rows.add(new String[]{al.name, al.singer, "/qqmusic album " + al.mid});
                }
                sendList(player, "专辑搜索：" + keyword, rows);
            } catch (Exception e) {
                message(player, "专辑搜索失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    /** Songs of an album; an empty mid means "the album of the current track". */
    public static void showAlbum(ServerPlayer player, String albumMid, int limit) {
        String mid = albumMid == null ? "" : albumMid.trim();
        if (mid.isEmpty()) {
            Current c = current;
            if (c == null || c.song.albumMid.isEmpty()) {
                message(player, "当前没有在播放，或这首歌没有专辑信息", ChatFormatting.YELLOW);
                message(player, "用 /qqmusic albums <关键词> 搜专辑", ChatFormatting.GRAY);
                return;
            }
            mid = c.song.albumMid;
            message(player, "正在读取专辑「" + c.song.album + "」…", ChatFormatting.GRAY);
        } else {
            message(player, "正在读取专辑…", ChatFormatting.GRAY);
        }
        final String albumM = mid;
        IO.submit(() -> {
            try {
                List<QqApi.Song> songs = QqApi.albumSongs(albumM, Math.max(1, Math.min(100, limit)), cookies());
                publishSongs(player, "专辑歌曲（点击歌名播放）：", songs);
            } catch (Exception e) {
                message(player, "读取专辑失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    /** Toggles the red heart on the track that is playing right now. */
    public static void toggleFavorite(ServerPlayer player) {
        Current c = current;
        if (c == null) {
            message(player, "当前没有在播放", ChatFormatting.YELLOW);
            return;
        }
        QqApi.Song song = c.song;
        message(player, "正在读取收藏状态…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                boolean fav = QqApi.isFavorite(song.mid, cookies());
                boolean ok = QqApi.setFavorite(song, !fav, cookies());
                if (ok) {
                    message(player, (fav ? "已取消收藏：" : "已收藏到「我喜欢」：") + song.title + " - " + song.artist,
                            ChatFormatting.GREEN);
                } else {
                    message(player, "收藏失败：QQ 返回了错误码（登录态可能过期）", ChatFormatting.RED);
                }
            } catch (Exception e) {
                message(player, "收藏失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    /** Remembers the list for {@code /qqmusic play <n>} and prints it with clickable titles. */
    private static void publishSongs(ServerPlayer player, String header, List<QqApi.Song> songs) {
        LAST_SEARCH.put(player.getUUID(), songs);
        if (songs.isEmpty()) {
            message(player, "没有找到歌曲", ChatFormatting.YELLOW);
            return;
        }
        message(player, Component.literal(header).withStyle(ChatFormatting.AQUA));
        List<String[]> rows = new ArrayList<>();
        // long lists only live in the GUI: printing 180+ chat lines would flush the chat
        boolean withChatLines = songs.size() <= 30;
        if (!withChatLines) {
            message(player, "共 " + songs.size() + " 首，已打开列表（点击=加入队列，Shift+点击=立即播放）",
                    ChatFormatting.GRAY);
        }
        for (int i = 0; i < songs.size(); i++) {
            QqApi.Song s = songs.get(i);
            if (withChatLines) {
                Component line = Component.literal(" " + (i + 1) + ". ")
                        .withStyle(ChatFormatting.GRAY)
                        .append(Component.literal(s.title).withStyle(Style.EMPTY
                                .withColor(ChatFormatting.WHITE)
                                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                                        "/qqmusic add " + (i + 1)))
                                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                        Component.literal("点我加入队列（可连点）")))))
                        .append(Component.literal(" - " + s.artist
                                + (s.durationSec > 0 ? " [" + time(s.durationSec) + "]" : ""))
                                .withStyle(ChatFormatting.DARK_GRAY));
                message(player, line);
            }
            rows.add(new String[]{s.title + " - " + s.artist,
                    s.durationSec > 0 ? time(s.durationSec) : "",
                    "/qqmusic add " + (i + 1)});
        }
        sendList(player, header, rows);
    }

    /** Pushes a browsable list to the client GUI. */
    private static void sendList(ServerPlayer player, String title, List<String[]> rows) {
        if (player == null) return;
        int n = rows.size();
        String[] labels = new String[n];
        String[] subs = new String[n];
        String[] cmds = new String[n];
        for (int i = 0; i < n; i++) {
            labels[i] = rows.get(i)[0];
            subs[i] = rows.get(i)[1];
            cmds[i] = rows.get(i)[2];
        }
        toPlayer(player, new Msg.ListPacket(title, labels, subs, cmds));
    }

    /** Queue as a GUI list (clicking an entry just shows the status, it does not reorder). */
    public static void showQueue(ServerPlayer player) {
        List<String[]> rows = new ArrayList<>();
        Current c = current;
        if (c != null) {
            rows.add(new String[]{"▶ " + c.song.title + " - " + c.song.artist,
                    time((int) (c.elapsedMs() / 1000)) + (c.paused ? " 暂停" : ""), "/qqmusic status"});
        }
        for (QqApi.Song s : queueSnapshot()) {
            rows.add(new String[]{s.title + " - " + s.artist,
                    s.durationSec > 0 ? time(s.durationSec) : "", "/qqmusic status"});
        }
        if (rows.isEmpty()) {
            message(player, "队列是空的", ChatFormatting.YELLOW);
            return;
        }
        sendList(player, "播放队列", rows);
    }

    /** GUI pick from the list screen: queue it, or interrupt with it when {@code playNow}. */
    public static void onPick(Msg.PickPacket p, ServerPlayer player) {
        if (player == null) return;
        List<QqApi.Song> songs = lastSearch(player);
        if (p.index < 1 || p.index > songs.size()) {
            message(player, "列表已过期，请重新搜索一次", ChatFormatting.YELLOW);
            return;
        }
        if (!loggedIn()) {
            message(player, "还没登录 QQ 音乐：先点「微信扫码登录」", ChatFormatting.RED);
            return;
        }
        QqApi.Song song = songs.get(p.index - 1);
        if (p.playNow) {
            start(player, song);
        } else {
            enqueue(player, song);
        }
    }

    /** Adds the n-th result of the last search to the queue (or plays it when nothing is playing). */
    public static void addByIndex(ServerPlayer player, int index) {
        List<QqApi.Song> songs = lastSearch(player);
        if (index < 1 || index > songs.size()) {
            message(player, "没有第 " + index + " 首，先搜一次歌", ChatFormatting.YELLOW);
            return;
        }
        enqueue(player, songs.get(index - 1));
    }

    /** Searches a keyword and queues the first hit without interrupting the current track. */
    public static void addByKeyword(ServerPlayer player, String keyword) {
        if (keyword != null && !keyword.isBlank() && keyword.chars().allMatch(Character::isDigit)) {
            addByIndex(player, Integer.parseInt(keyword.trim()));
            return;
        }
        message(player, "正在搜索「" + keyword + "」…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                List<QqApi.Song> songs = QqApi.search(keyword, 1, cookies());
                if (songs.isEmpty()) {
                    message(player, "没搜到：" + keyword, ChatFormatting.YELLOW);
                    return;
                }
                LAST_SEARCH.put(player.getUUID(), songs);
                enqueue(player, songs.get(0));
            } catch (Exception e) {
                message(player, "搜索失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    /** Search for a keyword and play the first hit — that is what {@code /qqmusic play <text>} does. */
    public static void playByKeyword(ServerPlayer player, String keyword) {
        message(player, "正在搜索「" + keyword + "」…", ChatFormatting.GRAY);
        IO.submit(() -> {
            try {
                List<QqApi.Song> songs = QqApi.search(keyword, 1, cookies());
                if (songs.isEmpty()) {
                    message(player, "没搜到：" + keyword, ChatFormatting.YELLOW);
                    return;
                }
                LAST_SEARCH.put(player.getUUID(), songs);
                enqueue(player, songs.get(0));
            } catch (Exception e) {
                message(player, "搜索失败：" + shortMessage(e), ChatFormatting.RED);
            }
        });
    }

    public static List<QqApi.Song> lastSearch(ServerPlayer player) {
        return LAST_SEARCH.getOrDefault(player.getUUID(), List.of());
    }

    /** Plays a track now, or queues it when something is already playing. */
    public static void enqueue(ServerPlayer player, QqApi.Song song) {
        if (song == null) return;
        if (!loggedIn()) {
            message(player, "还没登录 QQ 音乐：先 /qqmusic login 扫码", ChatFormatting.RED);
            return;
        }
        ServerConfig cfg = ServerConfig.get();
        if (current == null) {
            start(player, song);
            return;
        }
        if (QUEUE.size() >= Math.max(1, cfg.maxQueue)) {
            message(player, "队列已满（" + cfg.maxQueue + " 首）", ChatFormatting.RED);
            return;
        }
        QUEUE.addLast(song);
        broadcast(Component.literal("[QQ音乐] " + player.getName().getString() + " 点歌：" + song.title
                + " - " + song.artist + "（队列第 " + (QUEUE.size()) + " 首）").withStyle(ChatFormatting.GRAY));
    }

    private static void start(ServerPlayer requester, QqApi.Song song) {
        if (!STARTING.compareAndSet(false, true)) {
            QUEUE.addLast(song);
            message(requester, "上一首还在缓冲，已加入队列", ChatFormatting.YELLOW);
            return;
        }
        IO.submit(() -> {
            QqApi.Song target = song;
            try {
                while (target != null) {
                    broadcast(Component.literal("[QQ音乐] 正在缓冲：" + target.title + " - " + target.artist)
                            .withStyle(ChatFormatting.GRAY));
                    try {
                        Path file = fetch(target);
                        int total = (int) Math.min(Integer.MAX_VALUE, Files.size(file));
                        Current c = new Current(target, file, total);
                        c.startedAt = System.currentTimeMillis();
                        current = c;
                        broadcast(statePacket(c, true));
                        broadcast(Component.literal("[QQ音乐] 正在播放：" + target.title + " - " + target.artist
                                + "（全服同步）").withStyle(ChatFormatting.GREEN));
                        fetchLyrics(target);
                        return;
                    } catch (Exception e) {
                        QQMusicBox.LOG.warn("[QQMusic] 缓冲失败: {}", target.title, e);
                        broadcast(Component.literal("[QQ音乐] 跳过「" + target.title + "」：" + shortMessage(e))
                                .withStyle(ChatFormatting.RED));
                        current = null;
                        target = QUEUE.pollFirst();
                    }
                }
                broadcast(Msg.StatePacket.stop());
            } finally {
                STARTING.set(false);
            }
        });
    }

    /** Fetches the lyrics in the background and pushes them to every client. */
    private static void fetchLyrics(QqApi.Song song) {
        IO.submit(() -> {
            try {
                QqApi.LyricsData data = QqApi.lyrics(song.mid, cookies());
                if (!data.lrc.isEmpty()) {
                    srvExecute(() -> Msg.toAll(new Msg.LyricsPacket(song.mid, data.lrc, data.trans)));
                    QQMusicBox.LOG.info("[QQMusic] 歌词已下发：{}（{} 字节{}）", song.title, data.lrc.length(),
                            data.trans.isEmpty() ? "" : "，带翻译");
                }
            } catch (Exception e) {
                QQMusicBox.LOG.debug("[QQMusic] 歌词获取失败 {}: {}", song.title, e.toString());
            }
        });
    }

    public static void next(ServerPlayer who) {
        Current c = current;
        if (c != null) c.stop();
        current = null;
        QqApi.Song song = QUEUE.pollFirst();
        if (song == null) {
            broadcast(Msg.StatePacket.stop());
            if (who != null) message(who, "队列已空", ChatFormatting.GRAY);
            return;
        }
        start(who, song);
    }

    public static void stop(ServerPlayer who) {
        Current c = current;
        if (c != null) c.stop();
        current = null;
        QUEUE.clear();
        broadcast(Msg.StatePacket.stop());
        if (who != null) message(who, "已停止播放并清空队列", ChatFormatting.GRAY);
    }

    public static void pause(ServerPlayer who) {
        Current c = current;
        if (c == null || c.paused) return;
        c.pausedPos = (int) c.elapsedMs();
        c.paused = true;
        broadcast(Msg.StatePacket.stop());
        if (who != null) message(who, "已暂停（/qqmusic resume 继续，客户端会自动跳到原位）", ChatFormatting.GRAY);
    }

    public static void resume(ServerPlayer who) {
        Current c = current;
        if (c == null || !c.paused) return;
        c.paused = false;
        c.basePos = c.pausedPos;
        c.startedAt = System.currentTimeMillis();
        broadcast(statePacket(c, true));
        if (who != null) message(who, "继续播放", ChatFormatting.GRAY);
    }

    public static void setVolume(int percent) {
        volume = Math.max(0, Math.min(100, percent));
        ServerConfig.get().volume = volume;
        ServerConfig.get().save();
        srvExecute(() -> Msg.toAll(new Msg.VolumePacket(volume)));
    }

    public static int volume() {
        return volume;
    }

    public static Current current() {
        return current;
    }

    public static List<QqApi.Song> queueSnapshot() {
        return new ArrayList<>(QUEUE);
    }

    // ================================================================== download / cache

    private static Path fetch(QqApi.Song song) throws IOException, InterruptedException {
        ServerConfig cfg = ServerConfig.get();
        String quality = "320".equals(cfg.quality) ? "320" : "128";
        Path file = cacheDir().resolve(song.mid + "." + quality + ".mp3");
        if (Files.isRegularFile(file) && Files.size(file) > 1024) {
            return file;
        }
        Files.createDirectories(cacheDir());
        QqApi.PlayUrl url = QqApi.songUrl(song, cookies(), quality);
        if (url == null) {
            String why = QqApi.lastVkeyError();
            throw new IOException(why.isEmpty() ? "该歌曲取流失败（128/320 都试过了）" : why);
        }
        Path tmp = cacheDir().resolve(song.mid + ".part");
        java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(15))
                .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
                .build();
        java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url.url))
                .header("User-Agent", QqApi.UA)
                .header("Referer", "https://y.qq.com/")
                .timeout(java.time.Duration.ofMinutes(3))
                .GET().build();
        java.net.http.HttpResponse<java.io.InputStream> resp =
                client.send(req, java.net.http.HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() != 200) {
            throw new IOException("音频下载失败 (HTTP " + resp.statusCode() + ")");
        }
        try (java.io.InputStream in = resp.body()) {
            Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
        }
        if (Files.size(tmp) < 16 * 1024) {
            Files.deleteIfExists(tmp);
            throw new IOException("下载到的音频太小，可能被拒绝访问");
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        return file;
    }

    private static void pruneCache() {
        long limit = Math.max(50, ServerConfig.get().cacheLimitMb) * 1024L * 1024L;
        try (Stream<Path> files = Files.list(cacheDir())) {
            List<Path> list = new ArrayList<>();
            long total = 0;
            for (Path p : (Iterable<Path>) files::iterator) {
                if (!Files.isRegularFile(p)) continue;
                total += Files.size(p);
                list.add(p);
            }
            if (total <= limit) return;
            list.sort(Comparator.comparingLong(p -> {
                try {
                    return Files.getLastModifiedTime(p).toMillis();
                } catch (IOException e) {
                    return 0L;
                }
            }));
            for (Path p : list) {
                if (total <= limit) break;
                total -= Files.size(p);
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            QQMusicBox.LOG.warn("[QQMusic] 清理缓存失败: {}", e.toString());
        }
    }

    // ================================================================== audio serving

    public static void onAudioRequest(Msg.AudioReqPacket req, ServerPlayer player) {
        Current c = current;
        if (player == null || c == null || !c.song.mid.equals(req.mid)) return;
        int len = Math.max(1, Math.min(CHUNK, req.length));
        int off = Math.max(0, req.offset);
        if (off >= c.totalBytes) {
            Msg.toPlayer(player, new Msg.AudioChunkPacket(c.song.mid, c.totalBytes, c.totalBytes, new byte[0]));
            return;
        }
        len = Math.min(len, c.totalBytes - off);
        byte[] data;
        try (RandomAccessFile raf = new RandomAccessFile(c.file.toFile(), "r")) {
            data = new byte[len];
            raf.seek(off);
            raf.readFully(data);
        } catch (IOException e) {
            QQMusicBox.LOG.warn("[QQMusic] 读取缓存失败: {}", e.toString());
            return;
        }
        Msg.toPlayer(player, new Msg.AudioChunkPacket(c.song.mid, off, c.totalBytes, data));
    }

    // ================================================================== helpers

    public static final class Current {
        public final QqApi.Song song;
        public final Path file;
        public final int totalBytes;
        volatile long startedAt;
        volatile int basePos;
        volatile boolean paused;
        volatile int pausedPos;

        Current(QqApi.Song song, Path file, int totalBytes) {
            this.song = song;
            this.file = file;
            this.totalBytes = totalBytes;
        }

        public long elapsedMs() {
            if (paused) return pausedPos;
            return basePos + (System.currentTimeMillis() - startedAt);
        }

        /** Track length; falls back to a bitrate estimate when the search result had no duration. */
        public int durationMs() {
            if (song.durationSec > 0) return song.durationSec * 1000;
            return totalBytes <= 0 ? 180_000 : (int) Math.max(30_000L, totalBytes / 16L);
        }

        void stop() {
            paused = true;
            pausedPos = (int) elapsedMs();
        }
    }

    private static Msg.StatePacket statePacket(Current c, boolean play) {
        return new Msg.StatePacket((byte) (play ? 1 : 0), c.song.mid, c.song.title, c.song.artist, c.song.album,
                c.durationMs(), (int) Math.max(0, c.elapsedMs()), c.totalBytes);
    }

    private static void broadcast(Msg.StatePacket packet) {
        srvExecute(() -> Msg.toAll(packet));
    }

    public static void broadcast(Component component) {
        srvExecute(() -> {
            MinecraftServer srv = server;
            if (srv != null) {
                srv.getPlayerList().broadcastSystemMessage(component, false);
            }
        });
    }

    private static void message(ServerPlayer player, String text, ChatFormatting color) {
        message(player, Component.literal(text).withStyle(color));
    }

    private static void message(ServerPlayer player, Component body) {
        Component line = Component.literal("[QQ音乐] ").withStyle(ChatFormatting.AQUA).append(body);
        if (player == null) {
            broadcast(line);
        } else {
            srvExecute(() -> player.sendSystemMessage(line));
        }
    }

    private static void toPlayer(ServerPlayer player, CustomPacketPayload packet) {
        if (player == null) return;
        srvExecute(() -> {
            try {
                Msg.toPlayer(player, packet);
            } catch (Exception ignored) {
                // player may have disconnected while the login thread was working
            }
        });
    }

    private static void srvExecute(Runnable r) {
        MinecraftServer srv = server;
        if (srv != null) {
            srv.execute(r);
        }
    }

    public static String time(int seconds) {
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private static String shortMessage(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        return m.length() > 120 ? m.substring(0, 120) : m;
    }
}
