package com.qqmusicbox;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Server side settings, {@code config/qqmusicbox-server.json}.
 * <p>
 * The account itself is <em>not</em> stored here: cookies live in
 * {@code config/qqmusicbox/session.json} so the config file stays shareable.
 */
public final class ServerConfig {

    public static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static volatile ServerConfig instance;

    /** default playback volume, 0-100 (players can still use the "Jukebox/Note Blocks" slider) */
    public volatile int volume = 100;
    /** how many tracks may wait in the queue */
    public volatile int maxQueue = 50;
    /** prune the audio cache above this size (MB) */
    public volatile int cacheLimitMb = 1200;
    /**
     * OGG bitrate tier: "96" / "128" / "192" / "256" / "320" (CBR kbit/s) or "max" (VBR ~400 kbit/s).
     * Higher sounds better but the pack the clients download gets bigger.
     */
    public volatile String quality = "max";
    /** auto-start the next queued track when one ends */
    public volatile boolean autoNext = true;

    private ServerConfig() {
    }

    public static ServerConfig get() {
        ServerConfig c = instance;
        if (c == null) {
            synchronized (ServerConfig.class) {
                c = instance;
                if (c == null) {
                    c = load();
                    instance = c;
                }
            }
        }
        return c;
    }

    public static synchronized void reload() {
        instance = null;
        get();
    }

    public static Path path() {
        return FMLPaths.CONFIGDIR.get().resolve("qqmusicbox-server.json");
    }

    public static ServerConfig load() {
        Path p = path();
        ServerConfig cfg = new ServerConfig();
        if (Files.isRegularFile(p)) {
            try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                ServerConfig read = GSON.fromJson(r, ServerConfig.class);
                if (read != null) {
                    cfg = read;
                }
            } catch (Exception e) {
                QQMusicBox.LOG.warn("[QQMusic] 读取服务端配置失败，使用默认值: {}", e.toString());
            }
        }
        instance = cfg;
        cfg.save();
        return cfg;
    }

    public void save() {
        Path p = path();
        try {
            Files.createDirectories(p.getParent());
            try (Writer w = Files.newBufferedWriter(p, StandardCharsets.UTF_8)) {
                GSON.toJson(this, w);
            }
        } catch (IOException e) {
            QQMusicBox.LOG.warn("[QQMusic] 写入服务端配置失败: {}", e.toString());
        }
    }
}
