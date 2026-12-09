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
import java.util.LinkedHashMap;
import java.util.Map;

/** Client settings, {@code config/qqmusicbox-client.json}. */
public final class ClientConfig {

    public static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile ClientConfig instance;

    // ---------------- playback
    /** personal volume, 0-100 (multiplied with the server volume) */
    public volatile int volume = 100;
    public volatile boolean muted = false;
    public volatile boolean showHud = true;

    // ---------------- lyrics
    public volatile boolean lyricsEnabled = true;
    /** show the translation line under each lyric line */
    public volatile boolean lyricsTrans = true;
    /** how many lyric lines stay visible (odd numbers look best) */
    public volatile int lyricsLines = 3;
    /** line colour, #RRGGBB */
    public volatile String lyricsColor = "#8FE3FF";
    public volatile String lyricsTransColor = "#9AA0A6";
    /** anchor position in percent of the screen (0-100) */
    public volatile int lyricsX = 50;
    public volatile int lyricsY = 72;
    /** text scale in percent */
    public volatile int lyricsScale = 100;
    /** "h" = horizontal lines, "v" = vertical (one character per row) */
    public volatile String lyricsDirection = "h";
    public volatile boolean lyricsShadow = true;

    // ---------------- effects
    public volatile boolean fxEnabled = true;
    /** last used preset name */
    public volatile String fxPreset = "原声";
    public volatile int fxPreamp = 0;      // dB, -12..12
    public volatile int fxBass = 0;        // 60 Hz
    public volatile int fxLow = 0;         // 250 Hz
    public volatile int fxMid = 0;         // 1 kHz
    public volatile int fxHigh = 0;        // 4 kHz
    public volatile int fxAir = 0;         // 12 kHz
    public volatile int fxReverb = 0;      // 0..100 wet
    public volatile int fxDelay = 0;       // 0..100 wet
    public volatile int fxWidth = 100;     // stereo width %, 0..200
    public volatile int fxComp = 0;        // 0..100 compressor amount
    /** user saved presets: name -> values */
    public volatile Map<String, FxPreset> presets = new LinkedHashMap<>();

    private ClientConfig() {
    }

    /** A named bundle of effect settings, both built-in and user saved. */
    public static final class FxPreset {
        public int preamp;
        public int bass;
        public int low;
        public int mid;
        public int high;
        public int air;
        public int reverb;
        public int delay;
        public int width = 100;
        public int comp;

        public FxPreset() {
        }

        public FxPreset(int preamp, int bass, int low, int mid, int high, int air,
                        int reverb, int delay, int width, int comp) {
            this.preamp = preamp;
            this.bass = bass;
            this.low = low;
            this.mid = mid;
            this.high = high;
            this.air = air;
            this.reverb = reverb;
            this.delay = delay;
            this.width = width;
            this.comp = comp;
        }
    }

    public static ClientConfig get() {
        ClientConfig c = instance;
        if (c == null) {
            synchronized (ClientConfig.class) {
                c = instance;
                if (c == null) {
                    c = load();
                    instance = c;
                }
            }
        }
        return c;
    }

    public static Path path() {
        return FMLPaths.CONFIGDIR.get().resolve("qqmusicbox-client.json");
    }

    public static ClientConfig load() {
        Path p = path();
        ClientConfig cfg = new ClientConfig();
        if (Files.isRegularFile(p)) {
            try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                ClientConfig read = GSON.fromJson(r, ClientConfig.class);
                if (read != null) cfg = read;
            } catch (Exception e) {
                QQMusicBox.LOG.warn("[QQMusic] 读取客户端配置失败，使用默认值: {}", e.toString());
            }
        }
        if (cfg.presets == null) cfg.presets = new LinkedHashMap<>();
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
            QQMusicBox.LOG.warn("[QQMusic] 写入客户端配置失败: {}", e.toString());
        }
    }

    /** Built-in presets, tuned from the usual 10-band curves squashed into five bands. */
    public static Map<String, FxPreset> builtInPresets() {
        Map<String, FxPreset> m = new LinkedHashMap<>();
        m.put("原声", new FxPreset(0, 0, 0, 0, 0, 0, 0, 0, 100, 0));
        m.put("流行", new FxPreset(1, 3, 2, -1, 2, 3, 8, 0, 105, 15));
        m.put("摇滚", new FxPreset(1, 5, 3, -2, 3, 4, 12, 0, 110, 30));
        m.put("人声", new FxPreset(2, -3, 0, 4, 2, 1, 6, 0, 95, 40));
        m.put("低音", new FxPreset(0, 9, 6, -2, 0, 0, 4, 0, 100, 20));
        m.put("电子", new FxPreset(1, 6, 2, -3, 4, 6, 20, 10, 115, 25));
        m.put("夜间", new FxPreset(0, 2, 0, 1, -2, -4, 10, 0, 90, 60));
        m.put("音乐厅", new FxPreset(0, 1, 0, 0, 1, 2, 55, 20, 120, 15));
        m.put("现场", new FxPreset(1, 2, 1, 0, 2, 3, 35, 8, 110, 25));
        m.put("老唱片", new FxPreset(0, 3, 2, 0, -4, -8, 8, 0, 85, 45));
        return m;
    }

    /** All presets: built-ins first, user ones afterwards. */
    public Map<String, FxPreset> allPresets() {
        Map<String, FxPreset> m = builtInPresets();
        m.putAll(presets);
        return m;
    }
}
