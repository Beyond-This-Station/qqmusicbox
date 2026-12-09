package com.qqmusicbox.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.qqmusicbox.QQMusicBox;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal QQ Music web client.
 * <p>
 * Everything here talks to the same endpoints the y.qq.com web player uses, so no third-party
 * service has to be installed: QR login goes through {@code ptlogin2.qq.com} +
 * {@code graph.qq.com/oauth2.0/authorize} + {@code QQConnectLogin.LoginServer}, and search /
 * play URLs go through {@code u.y.qq.com/cgi-bin/musicu.fcg}.
 */
public final class QqApi {

    public static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final String MUSICU = "https://u.y.qq.com/cgi-bin/musicu.fcg";
    private static final String LOGIN_REFERER = "https://xui.ptlogin2.qq.com/";
    private static final String QR_U1 = "https%3A%2F%2Fgraph.qq.com%2Foauth2.0%2Flogin_jump";

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(12))
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private static final Pattern PTUI_CB = Pattern.compile("ptuiCB\\('(\\d+)'\\s*,\\s*'[^']*'\\s*,\\s*'([^']*)'\\s*,\\s*'[^']*'\\s*,\\s*'([^']*)'\\s*,\\s*'([^']*)'");
    private static final Pattern CODE_PARAM = Pattern.compile("[?&]code=([^&#\\s]+)");

    private QqApi() {
    }

    // ================================================================== plain HTTP

    public static final class Resp {
        public final int status;
        public final byte[] body;
        public final List<String> setCookies;
        public final String location;

        Resp(int status, byte[] body, List<String> setCookies, String location) {
            this.status = status;
            this.body = body;
            this.setCookies = setCookies;
            this.location = location;
        }

        public String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        public JsonObject json() {
            try {
                JsonElement el = JsonParser.parseString(text());
                return el.isJsonObject() ? el.getAsJsonObject() : null;
            } catch (Exception e) {
                return null;
            }
        }
    }

    private static Resp send(HttpRequest.Builder builder) throws IOException, InterruptedException {
        builder.timeout(Duration.ofSeconds(20));
        HttpResponse<byte[]> r = CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        return new Resp(r.statusCode(), r.body(), r.headers().allValues("set-cookie"),
                r.headers().firstValue("location").orElse(null));
    }

    private static Resp get(String url, Map<String, String> headers) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).GET().header("User-Agent", UA);
        headers.forEach(b::header);
        return send(b);
    }

    private static Resp postJson(String url, String body, Map<String, String> headers)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .header("User-Agent", UA)
                .header("Content-Type", "application/json;charset=utf-8")
                .header("Referer", "https://y.qq.com/")
                .header("Origin", "https://y.qq.com");
        headers.forEach(b::header);
        return send(b);
    }

    // ================================================================== cookies

    public static Map<String, String> parseCookieString(String cookie) {
        Map<String, String> out = new LinkedHashMap<>();
        if (cookie == null) return out;
        for (String part : cookie.split(";")) {
            String s = part.trim();
            int i = s.indexOf('=');
            if (i > 0) out.put(s.substring(0, i).trim(), s.substring(i + 1).trim());
        }
        return out;
    }

    /** Merge Set-Cookie headers into the jar. Deletions (empty value) are ignored on purpose. */
    public static void mergeSetCookies(Map<String, String> jar, List<String> setCookies) {
        for (String line : setCookies) {
            if (line == null) continue;
            String pair = line.split(";", 2)[0].trim();
            int i = pair.indexOf('=');
            if (i <= 0) continue;
            String name = pair.substring(0, i).trim();
            String value = pair.substring(i + 1).trim();
            if (!name.isEmpty() && !value.isEmpty()) jar.put(name, value);
        }
    }

    public static String cookieHeader(Map<String, String> jar) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : jar.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    // ================================================================== hashes / ids

    /** QQ's classic hash33, used for {@code ptqrtoken}. */
    public static int hash33(String s) {
        int h = 0;
        for (int i = 0; i < s.length(); i++) h += (h << 5) + s.charAt(i);
        return 2147483647 & h;
    }

    /** g_tk derived from p_skey / musickey. */
    public static int gtk(String key) {
        int h = 5381;
        for (int i = 0; i < key.length(); i++) h += (h << 5) + key.charAt(i);
        return h & 0x7fffffff;
    }

    /** Stable 32 hex char device id derived from a seed, so the account is not treated as a new device. */
    public static String stableGuid(String seed) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(seed.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.append(String.format(Locale.ROOT, "%02x", d[i]));
            return sb.toString();
        } catch (Exception e) {
            return Long.toHexString(System.nanoTime());
        }
    }

    public static String digitsOnly(String s) {
        if (s == null) return "0";
        String d = s.replaceAll("\\D", "");
        return d.isEmpty() ? "0" : d;
    }

    // ================================================================== login

    public static final class Qr {
        public final byte[] png;
        public final String qrsig;
        public final int ptqrtoken;

        Qr(byte[] png, String qrsig, int ptqrtoken) {
            this.png = png;
            this.qrsig = qrsig;
            this.ptqrtoken = ptqrtoken;
        }
    }

    /** status: waiting / scanned / expired / refused / success / error */
    public static final class Poll {
        public final String status;
        public final String url;
        public final String nickname;
        public final String msg;

        Poll(String status, String url, String nickname, String msg) {
            this.status = status;
            this.url = url;
            this.nickname = nickname;
            this.msg = msg;
        }
    }

    public static Qr qrShow() throws IOException, InterruptedException {
        String url = "https://ssl.ptlogin2.qq.com/ptqrshow?appid=716027609&e=2&l=M&s=3&d=72&v=4&t=" + Math.random()
                + "&daid=383&pt_3rd_aid=100497308&u1=" + QR_U1;
        Resp r = get(url, Map.of("Referer", LOGIN_REFERER));
        String qrsig = null;
        for (String sc : r.setCookies) {
            Matcher m = Pattern.compile("qrsig=([^;]+)").matcher(sc);
            if (m.find()) qrsig = m.group(1);
        }
        if (qrsig == null || r.body.length < 100) {
            throw new IOException("二维码获取失败 (HTTP " + r.status + ", " + r.body.length + " bytes)");
        }
        return new Qr(r.body, qrsig, hash33(qrsig));
    }

    public static Poll qrPoll(String qrsig, int ptqrtoken) throws IOException, InterruptedException {
        String url = "https://ssl.ptlogin2.qq.com/ptqrlogin?u1=" + QR_U1
                + "&ptqrtoken=" + ptqrtoken + "&ptredirect=0&h=1&t=1&g=1&from_ui=1&ptlang=2052"
                + "&action=0-0-" + System.currentTimeMillis() + "&js_ver=20102616&js_type=1&pt_uistyle=40"
                + "&aid=716027609&daid=383&pt_3rd_aid=100497308&has_onekey=1";
        Resp r = get(url, Map.of("Referer", LOGIN_REFERER, "Cookie", "qrsig=" + qrsig));
        String text = r.text();
        Matcher m = PTUI_CB.matcher(text);
        if (!m.find()) {
            return new Poll("error", null, null, "扫码状态无法识别: " + shortText(text));
        }
        String code = m.group(1);
        String target = m.group(2);
        String message = m.group(3);
        String nick = m.group(4);
        switch (code) {
            case "0":
                return new Poll("success", target, nick, message);
            case "65":
                return new Poll("expired", null, nick, "二维码已失效");
            case "66":
                return new Poll("waiting", null, nick, "等待手机扫码");
            case "67":
                return new Poll("scanned", null, nick, "已扫码，请在手机上确认");
            case "68":
                return new Poll("refused", null, nick, "已在手机上取消登录");
            default:
                return new Poll("error", null, nick, "扫码失败 (" + code + ") " + message);
        }
    }

    /**
     * Full second half of the login: follow the ptlogin redirect chain to get {@code p_skey},
     * exchange it for an OAuth {@code code}, then let {@code QQConnectLogin} turn that into the
     * music cookies ({@code qm_keyst}, {@code uin}).
     *
     * @return the merged cookie jar on success
     */
    public static Map<String, String> finishLogin(String successUrl, Map<String, String> jar, String guid)
            throws IOException, InterruptedException {
        Map<String, String> cookies = new LinkedHashMap<>(jar);

        // 1. follow the redirect chain, collecting cookies (this is where p_skey appears)
        String hop = successUrl;
        for (int i = 0; i < 5 && hop != null && !hop.isEmpty(); i++) {
            Resp r = get(hop, Map.of("Cookie", cookieHeader(cookies)));
            mergeSetCookies(cookies, r.setCookies);
            boolean redirect = r.status >= 300 && r.status < 400 && r.location != null && !r.location.isEmpty();
            hop = redirect ? r.location : null;
        }

        String pSkey = cookies.get("p_skey");
        if (pSkey == null || pSkey.isEmpty()) {
            throw new IOException("登录票据缺少 p_skey（QQ 登录态未建立）");
        }

        // 2. OAuth authorize -> code
        String form = "response_type=code"
                + "&client_id=100497308"
                + "&redirect_uri=" + URLEncoder.encode("https://y.qq.com/portal/wx_redirect.html?login_type=1&surl=https://y.qq.com/", StandardCharsets.UTF_8)
                + "&scope=get_user_info%2Cget_app_friends"
                + "&state=state"
                + "&switch="
                + "&from_ptlogin=1"
                + "&src=1"
                + "&update_auth=1"
                + "&openapi=1010_1030"
                + "&g_tk=" + gtk(pSkey)
                + "&auth_time=" + System.currentTimeMillis()
                + "&ui=" + guid;
        Resp auth = send(HttpRequest.newBuilder(URI.create("https://graph.qq.com/oauth2.0/authorize"))
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .header("User-Agent", UA)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Cookie", cookieHeader(cookies))
                .header("Referer", "https://graph.qq.com/oauth2.0/show")
                .header("Origin", "https://graph.qq.com"));
        mergeSetCookies(cookies, auth.setCookies);
        String code = extractCode(auth.location);
        if (code == null || code.isEmpty()) {
            code = extractCode(auth.text());
        }
        if (code == null || code.isEmpty()) {
            throw new IOException("OAuth 授权换码失败 (HTTP " + auth.status + ")");
        }

        // 3. code -> music cookies
        JsonObject comm = new JsonObject();
        comm.addProperty("ct", 24);
        comm.addProperty("cv", 4747474);
        comm.addProperty("platform", "yqq.json");
        comm.addProperty("uin", 0);
        comm.addProperty("format", "json");
        comm.addProperty("inCharset", "utf-8");
        comm.addProperty("outCharset", "utf-8");
        comm.addProperty("notice", 0);
        comm.addProperty("need_new_code", 1);
        JsonObject param = new JsonObject();
        param.addProperty("code", code);
        JsonObject req = new JsonObject();
        req.addProperty("module", "QQConnectLogin.LoginServer");
        req.addProperty("method", "QQLogin");
        req.add("param", param);
        JsonObject payload = new JsonObject();
        payload.add("comm", comm);
        payload.add("req_0", req);

        Resp login = postJson(MUSICU, payload.toString(), Map.of("Cookie", cookieHeader(cookies)));
        mergeSetCookies(cookies, login.setCookies);

        // some responses carry the key in the json body instead of a Set-Cookie
        JsonObject body = login.json();
        if (body != null) {
            JsonObject r0 = body.has("req_0") && body.get("req_0").isJsonObject() ? body.getAsJsonObject("req_0") : body;
            JsonObject data = r0.has("data") && r0.get("data").isJsonObject() ? r0.getAsJsonObject("data") : r0;
            putIfPresent(cookies, data, "musickey", "qm_keyst");
            putIfPresent(cookies, data, "musicid", "uin");
            putIfPresent(cookies, data, "str_musicid", "uin");
            putIfPresent(cookies, data, "encryptUin", "euin");
            if (data.has("code") && data.get("code").isJsonPrimitive()) {
                int c = data.get("code").getAsInt();
                if (c != 0 && !cookies.containsKey("qm_keyst")) {
                    throw new IOException("QQ音乐登录失败 (code " + c + ")");
                }
            }
        }
        if (!cookies.containsKey("qm_keyst") && !cookies.containsKey("qqmusic_key")) {
            throw new IOException("登录成功但没拿到音乐凭证 (qm_keyst)");
        }
        cookies.computeIfAbsent("uin", k -> cookies.getOrDefault("qqmusic_uin", ""));
        cookies.put("guid", guid);
        return cookies;
    }

    private static void putIfPresent(Map<String, String> jar, JsonObject obj, String field, String cookie) {
        if (obj.has(field) && obj.get(field).isJsonPrimitive()) {
            JsonElement el = obj.get(field);
            String v = el.getAsString();
            if (v != null && !v.isEmpty() && !"0".equals(v)) {
                if ("uin".equals(cookie)) v = digitsOnly(v);
                jar.put(cookie, v);
            }
        }
    }

    private static String extractCode(String s) {
        if (s == null) return null;
        Matcher m = CODE_PARAM.matcher(s);
        return m.find() ? m.group(1) : null;
    }

    private static String shortText(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 120 ? t.substring(0, 120) : t;
    }

    // ================================================================== search

    public static final class Song {
        public final String mid;
        /** numeric id, needed for write operations such as favouriting */
        public final long id;
        public final String title;
        public final String artist;
        public final String album;
        public final String albumMid;
        /** the media id used when building the play filename; differs from mid for some songs */
        public final String mediaMid;
        public final int durationSec;

        public Song(String mid, long id, String title, String artist, String album, String albumMid,
                    String mediaMid, int durationSec) {
            this.mid = mid;
            this.id = id;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.albumMid = albumMid;
            this.mediaMid = mediaMid == null || mediaMid.isEmpty() ? mid : mediaMid;
            this.durationSec = durationSec;
        }
    }

    public static List<Song> search(String keyword, int limit, Map<String, String> cookies) throws IOException, InterruptedException {
        String uin = digitsOnly(cookies.getOrDefault("uin", cookies.getOrDefault("qqmusic_uin", "0")));
        String guid = cookies.getOrDefault("guid", stableGuid("anon:" + keyword));

        JsonObject comm = new JsonObject();
        comm.addProperty("ct", 19);
        comm.addProperty("cv", 2201);
        comm.addProperty("uin", uin);
        comm.addProperty("guid", guid);
        if (cookies.containsKey("qm_keyst")) {
            comm.addProperty("authst", cookies.get("qm_keyst"));
        }

        JsonObject param = new JsonObject();
        param.addProperty("query", keyword);
        param.addProperty("search_type", 0);
        param.addProperty("num_per_page", Math.max(1, Math.min(50, limit)));
        param.addProperty("page_num", 1);
        param.addProperty("search_id", (System.currentTimeMillis() / 1000) + "" + (int) (Math.random() * 100000));
        param.addProperty("highlight", 1);

        JsonObject req = new JsonObject();
        req.addProperty("module", "music.search.SearchCgiService");
        req.addProperty("method", "DoSearchForQQMusicMobile");
        req.add("param", param);

        JsonObject payload = new JsonObject();
        payload.add("comm", comm);
        payload.add("req_0", req);

        Resp r = postJson(MUSICU, payload.toString(), cookieHeaders(cookies));
        JsonObject body = r.json();
        if (body == null) throw new IOException("搜索返回不是 JSON (HTTP " + r.status + ")");

        List<Song> songs = new ArrayList<>();
        JsonObject data = dig(body, "req_0", "data");
        if (data != null) {
            JsonObject inner = data.has("body") && data.get("body").isJsonObject() ? data.getAsJsonObject("body") : data;
            JsonArray items = inner.has("item_song") ? inner.getAsJsonArray("item_song") : null;
            if (items == null && inner.has("song") && inner.get("song").isJsonObject()) {
                JsonObject song = inner.getAsJsonObject("song");
                if (song.has("list")) items = song.getAsJsonArray("list");
            }
            if (items != null) {
                for (JsonElement el : items) {
                    if (!el.isJsonObject()) continue;
                    Song parsed = songFrom(el.getAsJsonObject());
                    if (parsed != null) songs.add(parsed);
                }
            }
        }
        return songs;
    }

    private static Map<String, String> cookieHeaders(Map<String, String> cookies) {
        Map<String, String> jar = new LinkedHashMap<>(cookies);
        String uin = digitsOnly(cookies.getOrDefault("uin", "0"));
        if (!"0".equals(uin)) {
            jar.put("uin", uin);
            jar.put("qqmusic_uin", uin);
        }
        String keyst = cookies.getOrDefault("qm_keyst", cookies.get("qqmusic_key"));
        if (keyst != null) {
            jar.put("qm_keyst", keyst);
            jar.put("qqmusic_key", keyst);
        }
        return Map.of("Cookie", cookieHeader(jar));
    }

    // ================================================================== play url

    /** @return a direct https url and its byte size, or null when the account may not play it */
    public static PlayUrl songUrl(Song song, Map<String, String> cookies, String quality)
            throws IOException, InterruptedException {
        // VIP tracks are picky about the requested format, so try the configured one and then fall
        // back to the other common qualities before giving up.
        for (String q : new String[]{quality, "320", "128"}) {
            PlayUrl url = trySongUrl(song, cookies, q);
            if (url != null) return url;
        }
        return null;
    }

    /** Convenience overload for callers that only have a mid. */
    public static PlayUrl songUrl(String mid, Map<String, String> cookies, String quality)
            throws IOException, InterruptedException {
        return songUrl(new Song(mid, 0L, mid, "", "", "", mid, 0), cookies, quality);
    }

    /** Last upstream vkey rejection, so the player-facing message can say what happened. */
    private static volatile String lastVkeyError = "";

    public static String lastVkeyError() {
        return lastVkeyError;
    }

    /** Known QQ Music vkey result codes, shown to the player instead of a generic failure. */
    private static String vkeyErrorText(String result) {
        if (result == null || result.isEmpty()) return "取流失败";
        switch (result) {
            case "104003":
                return "该曲目需要会员权益，当前账号没有播放权限（result 104003）";
            case "101404":
                return "该曲目无版权或已下架（result 101404）";
            case "104004":
                return "账号登录态无效（result 104004）";
            default:
                return "取流失败（result " + result + "）";
        }
    }

    private static PlayUrl trySongUrl(Song song, Map<String, String> cookies, String quality)
            throws IOException, InterruptedException {
        String mid = song.mid;
        String mediaMid = song.mediaMid == null || song.mediaMid.isEmpty() ? mid : song.mediaMid;
        String uin = digitsOnly(cookies.getOrDefault("uin", cookies.getOrDefault("qqmusic_uin", "0")));
        String guid = cookies.getOrDefault("guid", stableGuid(mid));
        boolean high = "320".equals(quality) || "flac".equals(quality);
        String prefix = "flac".equals(quality) ? "F000" : (high ? "M800" : "M500");
        String ext = "flac".equals(quality) ? ".flac" : ".mp3";
        String filename = prefix + mediaMid + mediaMid + ext;

        JsonObject comm = new JsonObject();
        comm.addProperty("ct", 24);
        comm.addProperty("cv", 4747474);
        comm.addProperty("platform", "yqq.json");
        comm.addProperty("chid", "0");
        comm.addProperty("uin", uin);
        comm.addProperty("g_tk", 5381);
        comm.addProperty("g_tk_new_20200303", 5381);
        comm.addProperty("format", "json");
        comm.addProperty("inCharset", "utf-8");
        comm.addProperty("outCharset", "utf-8");
        comm.addProperty("notice", 0);
        comm.addProperty("need_new_code", 1);
        String tmeLoginType = cookies.getOrDefault("tmeLoginType", "");
        if (!tmeLoginType.isEmpty()) {
            try {
                comm.addProperty("tmeLoginType", Integer.parseInt(tmeLoginType));
            } catch (Exception ignored) {
            }
        }
        if (cookies.containsKey("qm_keyst")) {
            comm.addProperty("authst", cookies.get("qm_keyst"));
        }

        JsonObject param = new JsonObject();
        JsonArray filenames = new JsonArray();
        filenames.add(filename);
        JsonArray mids = new JsonArray();
        mids.add(mid);
        JsonArray types = new JsonArray();
        types.add(0);
        param.add("filename", filenames);
        param.addProperty("guid", guid);
        param.add("songmid", mids);
        param.add("songtype", types);
        param.addProperty("uin", uin);
        param.addProperty("loginflag", 1);
        param.addProperty("platform", "20");
        param.addProperty("ctx", 0);

        JsonObject req = new JsonObject();
        req.addProperty("module", "music.vkey.GetVkey");
        req.addProperty("method", "UrlGetVkey");
        req.add("param", param);

        JsonObject payloadObj = new JsonObject();
        payloadObj.add("comm", comm);
        payloadObj.add("req_0", req);

        Resp r = postJson(MUSICU, payloadObj.toString(), cookieHeaders(cookies));
        JsonObject body = r.json();
        if (body == null) {
            QQMusicBox.LOG.warn("[QQMusic] 取流返回非 JSON (HTTP {})", r.status);
            return null;
        }
        JsonObject data = dig(body, "req_0", "data");
        int code = body.has("req_0") && body.getAsJsonObject("req_0").has("code")
                ? body.getAsJsonObject("req_0").get("code").getAsInt() : 0;
        if (data == null || !data.has("midurlinfo") || !data.get("midurlinfo").isJsonArray()) {
            QQMusicBox.LOG.warn("[QQMusic] 取流无数据 mid={} quality={} code={}", mid, quality, code);
            return null;
        }
        JsonArray infos = data.getAsJsonArray("midurlinfo");
        if (infos.size() == 0) return null;
        JsonObject info = infos.get(0).getAsJsonObject();
        String purl = str(info, "purl");
        if (purl.isEmpty() || purl.contains("RS02")) {
            String result = str(info, "result");
            lastVkeyError = vkeyErrorText(result);
            QQMusicBox.LOG.info("[QQMusic] 取流为空 mid={} quality={} code={} result={} msg={} filename={}",
                    mid, quality, code, result, str(info, "msg"), filename);
            return null;
        }

        String sip = "https://ws.stream.qqmusic.qq.com/";
        if (data.has("sip") && data.get("sip").isJsonArray()) {
            JsonArray sips = data.getAsJsonArray("sip");
            for (JsonElement el : sips) {
                String s = el.getAsString();
                if (s != null && !s.isEmpty()) {
                    sip = s.replaceFirst("^http:", "https:");
                    break;
                }
            }
        }
        if (!sip.endsWith("/")) sip = sip + "/";
        if (purl.startsWith("/")) purl = purl.substring(1);
        long size = 0;
        for (String key : new String[]{"filesize", "size"}) {
            if (info.has(key) && info.get(key).isJsonPrimitive()) {
                try {
                    size = info.get(key).getAsLong();
                } catch (Exception ignored) {
                }
            }
        }
        return new PlayUrl(sip + purl, size);
    }

    public static final class PlayUrl {
        public final String url;
        public final long size;

        PlayUrl(String url, long size) {
            this.url = url;
            this.size = size;
        }
    }

    // ================================================================== user playlists

    public static final class Playlist {
        public final String name;
        public final long tid;
        public final int dirId;
        public final int songNum;

        Playlist(String name, long tid, int dirId, int songNum) {
            this.name = name;
            this.tid = tid;
            this.dirId = dirId;
            this.songNum = songNum;
        }
    }

    /** The account's own playlists, including the special "我喜欢" one (dirId 201). */
    public static List<Playlist> playlists(Map<String, String> cookies) throws IOException, InterruptedException {
        String uin = digitsOnly(cookies.getOrDefault("uin", cookies.getOrDefault("qqmusic_uin", "0")));
        JsonObject comm = webComm(uin, cookies);
        JsonObject param = new JsonObject();
        param.addProperty("uin", uin);

        JsonObject req = new JsonObject();
        req.addProperty("module", "music.musicasset.PlaylistBaseRead");
        req.addProperty("method", "GetPlaylistByUin");
        req.add("param", param);

        JsonObject payload = new JsonObject();
        payload.add("comm", comm);
        payload.add("req_0", req);

        Resp r = postJson(MUSICU, payload.toString(), cookieHeaders(cookies));
        if (DEBUG) QQMusicBox.LOG.info("[QQMusic][playlists] {}", abbreviate(r.text()));
        JsonObject body = r.json();
        List<Playlist> out = new ArrayList<>();
        if (body == null) return out;
        JsonObject data = dig(body, "req_0", "data");
        if (data == null) return out;
        if (!data.has("v_playlist") || !data.get("v_playlist").isJsonArray()) return out;
        for (JsonElement el : data.getAsJsonArray("v_playlist")) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String name = str(o, "dirName");
            long tid = o.has("tid") ? o.get("tid").getAsLong() : 0L;
            int dirId = o.has("dirId") ? o.get("dirId").getAsInt() : 0;
            int num = o.has("songNum") ? o.get("songNum").getAsInt() : 0;
            if (!name.isEmpty() && tid != 0L) out.add(new Playlist(name, tid, dirId, num));
        }
        return out;
    }

    /** Songs of a playlist. {@code tid} comes from {@link #playlists}. {@code limit <= 0} = all. */
    public static List<Song> playlistSongs(long tid, int limit, Map<String, String> cookies)
            throws IOException, InterruptedException {
        List<Song> out = new ArrayList<>();
        int want = limit <= 0 ? 1000 : Math.min(limit, 1000);
        int begin = 0;
        while (out.size() < want) {
            int pageSize = Math.min(100, want - out.size());
            List<Song> page = playlistSongsPage(tid, begin, pageSize, cookies);
            if (page.isEmpty()) break;
            out.addAll(page);
            begin += page.size();
            if (page.size() < pageSize) break;      // last page
        }
        return out;
    }

    /** One page of {@link #playlistSongs}; the interface caps at 100 per call. */
    private static List<Song> playlistSongsPage(long tid, int begin, int num, Map<String, String> cookies)
            throws IOException, InterruptedException {
        String uin = digitsOnly(cookies.getOrDefault("uin", cookies.getOrDefault("qqmusic_uin", "0")));
        JsonObject comm = webComm(uin, cookies);
        JsonObject param = new JsonObject();
        param.addProperty("disstid", tid);
        param.addProperty("dirid", 0);
        param.addProperty("tag", 0);
        param.addProperty("song_begin", begin);
        param.addProperty("song_num", Math.max(1, Math.min(100, num)));
        param.addProperty("userinfo", 0);
        param.addProperty("orderlist", 1);
        param.addProperty("onlysonglist", 1);

        JsonObject req = new JsonObject();
        req.addProperty("module", "music.srfDissInfo.DissInfo");
        req.addProperty("method", "CgiGetDiss");
        req.add("param", param);

        JsonObject payload = new JsonObject();
        payload.add("comm", comm);
        payload.add("req_0", req);

        Resp r = postJson(MUSICU, payload.toString(), cookieHeaders(cookies));
        if (DEBUG) QQMusicBox.LOG.info("[QQMusic][playlistSongs] {}", abbreviate(r.text()));
        JsonObject body = r.json();
        List<Song> out = new ArrayList<>();
        if (body == null) return out;
        JsonObject data = dig(body, "req_0", "data");
        if (data == null) return out;
        if (!data.has("songlist") || !data.get("songlist").isJsonArray()) return out;
        for (JsonElement el : data.getAsJsonArray("songlist")) {
            if (!el.isJsonObject()) continue;
            Song s = songFrom(el.getAsJsonObject());
            if (s != null) out.add(s);
        }
        return out;
    }

    private static JsonObject webComm(String uin, Map<String, String> cookies) {
        JsonObject comm = new JsonObject();
        comm.addProperty("ct", 24);
        comm.addProperty("cv", 4747474);
        comm.addProperty("platform", "yqq.json");
        comm.addProperty("chid", "0");
        comm.addProperty("uin", uin);
        String keyst = cookies.getOrDefault("qm_keyst", cookies.getOrDefault("qqmusic_key", ""));
        int gtk = keyst.isEmpty() ? 5381 : gtk(keyst);
        comm.addProperty("g_tk", gtk);
        comm.addProperty("g_tk_new_20200303", gtk);
        comm.addProperty("format", "json");
        comm.addProperty("inCharset", "utf-8");
        comm.addProperty("outCharset", "utf-8");
        comm.addProperty("notice", 0);
        comm.addProperty("need_new_code", 1);
        if (!keyst.isEmpty()) {
            comm.addProperty("authst", keyst);
        }
        return comm;
    }

    /** One song entry from a search / playlist response. */
    private static Song songFrom(JsonObject o) {
        String mid = str(o, "mid");
        if (mid.isEmpty()) mid = str(o, "songmid");
        String title = str(o, "title");
        if (title.isEmpty()) title = str(o, "name");
        if (title.isEmpty()) title = str(o, "songname");
        if (mid.isEmpty() || title.isEmpty()) return null;

        String artist = "";
        if (o.has("singer") && o.get("singer").isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement s : o.getAsJsonArray("singer")) {
                if (!s.isJsonObject()) continue;
                String n = str(s.getAsJsonObject(), "name");
                if (n.isEmpty()) n = str(s.getAsJsonObject(), "title");
                if (!n.isEmpty()) {
                    if (sb.length() > 0) sb.append('/');
                    sb.append(n);
                }
            }
            artist = sb.toString();
        }
        if (artist.isEmpty()) artist = str(o, "author");

        String album = "";
        if (o.has("album") && o.get("album").isJsonObject()) {
            album = str(o.getAsJsonObject("album"), "name");
            if (album.isEmpty()) album = str(o.getAsJsonObject("album"), "title");
        }
        int interval = o.has("interval") && o.get("interval").isJsonPrimitive() ? o.get("interval").getAsInt() : 0;
        long id = 0L;
        for (String k : new String[]{"id", "songId", "songid"}) {
            if (o.has(k) && o.get(k).isJsonPrimitive()) {
                try {
                    id = o.get(k).getAsLong();
                } catch (Exception ignored) {
                }
                if (id > 0) break;
            }
        }
        String albumMid = "";
        if (o.has("album") && o.get("album").isJsonObject()) {
            albumMid = str(o.getAsJsonObject("album"), "mid");
        }
        String mediaMid = "";
        if (o.has("file") && o.get("file").isJsonObject()) {
            mediaMid = str(o.getAsJsonObject("file"), "media_mid");
        }
        return new Song(mid, id, stripTags(title), stripTags(artist), stripTags(album), albumMid,
                mediaMid, interval);
    }

    // ================================================================== albums

    public static final class Album {
        public final String mid;
        public final String name;
        public final String singer;
        public final int songCount;

        Album(String mid, String name, String singer, int songCount) {
            this.mid = mid;
            this.name = name;
            this.singer = singer;
            this.songCount = songCount;
        }
    }

    /**
     * Searches albums through the smart-box suggestion endpoint (the "big" search CGI stopped
     * returning album results for this account type).
     */
    public static List<Album> albums(String keyword, Map<String, String> cookies)
            throws IOException, InterruptedException {
        String url = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?key="
                + java.net.URLEncoder.encode(keyword, StandardCharsets.UTF_8)
                + "&g_tk=5381&format=json&inCharset=utf8&outCharset=utf-8&notice=0"
                + "&platform=yqq.json&needNewCode=0";
        Resp r = get(url, Map.of("Referer", "https://y.qq.com/", "Cookie", cookieHeader(cookieHeaders(cookies))));
        if (DEBUG) QQMusicBox.LOG.info("[QQMusic][albums] {}", abbreviate(r.text()));
        JsonObject body = r.json();
        List<Album> out = new ArrayList<>();
        if (body == null) return out;
        JsonObject data = body.has("data") && body.get("data").isJsonObject() ? body.getAsJsonObject("data") : null;
        if (data == null || !data.has("album") || !data.get("album").isJsonObject()) return out;
        JsonObject album = data.getAsJsonObject("album");
        if (!album.has("itemlist") || !album.get("itemlist").isJsonArray()) return out;
        for (JsonElement el : album.getAsJsonArray("itemlist")) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String mid = str(o, "mid");
            String name = str(o, "name");
            if (mid.isEmpty() || name.isEmpty()) continue;
            out.add(new Album(mid, stripTags(name), stripTags(str(o, "singer")), 0));
        }
        return out;
    }

    private static String joinSingers(JsonArray arr) {
        StringBuilder sb = new StringBuilder();
        for (JsonElement s : arr) {
            if (!s.isJsonObject()) continue;
            String n = str(s.getAsJsonObject(), "name");
            if (n.isEmpty()) n = str(s.getAsJsonObject(), "title");
            if (!n.isEmpty()) {
                if (sb.length() > 0) sb.append('/');
                sb.append(n);
            }
        }
        return sb.toString();
    }

    /** All songs of an album (album mid as returned by {@link #albums}). */
    public static List<Song> albumSongs(String albumMid, int limit, Map<String, String> cookies)
            throws IOException, InterruptedException {
        String uin = digitsOnly(cookies.getOrDefault("uin", cookies.getOrDefault("qqmusic_uin", "0")));
        JsonObject comm = webComm(uin, cookies);
        JsonObject param = new JsonObject();
        param.addProperty("albumMId", albumMid);
        param.addProperty("begin", 0);
        param.addProperty("num", Math.max(1, Math.min(100, limit)));
        param.addProperty("order", 2);

        JsonObject req = new JsonObject();
        req.addProperty("module", "music.musichallAlbum.AlbumSongList");
        req.addProperty("method", "GetAlbumSongList");
        req.add("param", param);

        JsonObject payload = new JsonObject();
        payload.add("comm", comm);
        payload.add("req_0", req);

        Resp r = postJson(MUSICU, payload.toString(), cookieHeaders(cookies));
        if (DEBUG) QQMusicBox.LOG.info("[QQMusic][albumSongs] {}", abbreviate(r.text()));
        JsonObject body = r.json();
        List<Song> out = new ArrayList<>();
        if (body == null) return out;
        JsonObject data = dig(body, "req_0", "data");
        if (data == null) return out;
        if (!data.has("songList") || !data.get("songList").isJsonArray()) return out;
        for (JsonElement el : data.getAsJsonArray("songList")) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            JsonObject info = o.has("songInfo") && o.get("songInfo").isJsonObject()
                    ? o.getAsJsonObject("songInfo") : o;
            Song s = songFrom(info);
            if (s != null) out.add(s);
        }
        return out;
    }

    // ================================================================== favourites (red heart)

    /** true when the song is in the account's "我喜欢" playlist. */
    public static boolean isFavorite(String mid, Map<String, String> cookies) throws IOException, InterruptedException {
        List<Playlist> lists = playlists(cookies);
        Playlist fav = null;
        for (Playlist p : lists) {
            if (p.dirId == 201) {
                fav = p;
                break;
            }
        }
        if (fav == null) return false;
        for (Song s : playlistSongs(fav.tid, 100, cookies)) {
            if (s.mid.equals(mid)) return true;
        }
        return false;
    }

    /**
     * Adds / removes the song from "我喜欢". QQ rejects plain requests for this (error 80105), the
     * write has to go through the signed and ag-1 encrypted {@code musics.fcg} channel.
     */
    public static boolean setFavorite(Song song, boolean favorite, Map<String, String> cookies)
            throws IOException, InterruptedException {
        if (song.id <= 0) {
            throw new IOException("这首歌缺少数字 ID，写不了收藏");
        }
        JsonObject param = new JsonObject();
        param.addProperty("dirId", 201);
        JsonArray infos = new JsonArray();
        JsonObject info = new JsonObject();
        info.addProperty("songId", song.id);
        info.addProperty("songType", 0);
        infos.add(info);
        param.add("v_songInfo", infos);

        JsonObject resp = writeSigned("music.musicasset.PlaylistDetailWrite",
                favorite ? "AddSonglist" : "DelSonglist", param, cookies);
        if (resp == null) return false;
        JsonObject data = dig(resp, "req_0", "data");
        if (data == null) return false;
        if (data.has("retCode") && data.get("retCode").isJsonPrimitive()) {
            return data.get("retCode").getAsInt() == 0;
        }
        return false;
    }

    /** POSTs a musicu payload to the signed + AES-GCM encrypted endpoint and returns the JSON. */
    private static JsonObject writeSigned(String module, String method, JsonObject param,
                                          Map<String, String> cookies) throws IOException, InterruptedException {
        String uin = digitsOnly(cookies.getOrDefault("uin", cookies.getOrDefault("qqmusic_uin", "0")));
        JsonObject payload = new JsonObject();
        payload.add("comm", webComm(uin, cookies));
        JsonObject req = new JsonObject();
        req.addProperty("module", module);
        req.addProperty("method", method);
        req.add("param", param);
        payload.add("req_0", req);

        String plain = payload.toString();
        String sign = zzcSign(plain);
        byte[] body = ag1Encrypt(plain);
        String url = "https://u6.y.qq.com/cgi-bin/musics.fcg?_=" + System.currentTimeMillis()
                + "&encoding=ag-1&sign=" + sign;
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .POST(HttpRequest.BodyPublishers.ofString(java.util.Base64.getEncoder().encodeToString(body),
                        StandardCharsets.UTF_8))
                .header("User-Agent", UA)
                .header("Content-Type", "application/json;charset=utf-8")
                .header("Referer", "https://y.qq.com/")
                .header("Origin", "https://y.qq.com")
                .header("Cookie", cookieHeader(cookieHeaders(cookies)));
        HttpResponse<byte[]> r = CLIENT.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        String text = ag1Decrypt(r.body());
        if (DEBUG) QQMusicBox.LOG.info("[QQMusic][writeSigned {}] {}", method, abbreviate(text));
        try {
            JsonElement el = JsonParser.parseString(text);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Exception e) {
            QQMusicBox.LOG.warn("[QQMusic] 写入响应无法解析: {}", abbreviate(text));
            return null;
        }
    }

    private static final byte[] AG1_REQUEST_KEY = {
            (byte) 0xbd, 0x30, 0x5f, 0x10, (byte) 0xd0, (byte) 0xff, 0x74, (byte) 0xb6,
            (byte) 0xef, 0x54, (byte) 0xda, (byte) 0xb8, 0x35, (byte) 0xb5, (byte) 0xe1, (byte) 0xcf
    };
    private static final byte[] AG1_RESPONSE_KEY = {
            0x7a, 0x3f, (byte) 0x8c, 0x1d, 0x5e, (byte) 0x9b, 0x2f, 0x0a, 0x6c, 0x4d,
            0x7e, (byte) 0x8b, 0x1f, 0x3a, 0x5c, (byte) 0x9d, 0x0e, 0x2b, 0x6f, 0x4a, (byte) 0x81
    };
    private static final int[] SIGN_PART1 = {23, 14, 6, 36, 16, 7, 19};
    private static final int[] SIGN_PART2 = {16, 1, 32, 12, 19, 27, 8, 5};
    private static final int[] SIGN_SCRAMBLE = {89, 39, 179, 150, 218, 82, 58, 252, 177, 52,
            186, 123, 120, 64, 242, 133, 143, 161, 121, 179};

    /** The {@code zzc} signature used by the web player. */
    public static String zzcSign(String payload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : d) hex.append(String.format("%02X", b));
            String h = hex.toString();
            StringBuilder p1 = new StringBuilder();
            for (int i : SIGN_PART1) p1.append(h.charAt(i));
            StringBuilder p2 = new StringBuilder();
            for (int i : SIGN_PART2) p2.append(h.charAt(i));
            byte[] p3 = new byte[20];
            for (int i = 0; i < 20; i++) {
                p3[i] = (byte) (SIGN_SCRAMBLE[i] ^ Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16));
            }
            String b64 = java.util.Base64.getEncoder().encodeToString(p3).replaceAll("[\\\\/+=]", "");
            return ("zzc" + p1 + b64 + p2).toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] ag1Encrypt(String plain) throws IOException {
        try {
            byte[] iv = new byte[12];
            new java.security.SecureRandom().nextBytes(iv);
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,
                    new javax.crypto.spec.SecretKeySpec(AG1_REQUEST_KEY, "AES"),
                    new javax.crypto.spec.GCMParameterSpec(128, iv));
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return out;
        } catch (Exception e) {
            throw new IOException("ag-1 加密失败: " + e.getMessage(), e);
        }
    }

    private static String ag1Decrypt(byte[] raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length; i++) {
            sb.append((char) (raw[i] ^ AG1_RESPONSE_KEY[i % AG1_RESPONSE_KEY.length]));
        }
        return sb.toString();
    }

    // ================================================================== lyrics

    public static final class LyricsData {
        public final String lrc;
        public final String trans;

        LyricsData(String lrc, String trans) {
            this.lrc = lrc;
            this.trans = trans;
        }
    }

    /**
     * Plain LRC + translation. QQ also serves a per-character "QRC" format, but that one is
     * encrypted and the plain lyrics are enough for the overlay.
     */
    public static LyricsData lyrics(String mid, Map<String, String> cookies) throws IOException, InterruptedException {
        String uin = digitsOnly(cookies.getOrDefault("uin", cookies.getOrDefault("qqmusic_uin", "0")));
        String guid = cookies.getOrDefault("guid", stableGuid(mid));

        JsonObject comm = new JsonObject();
        comm.addProperty("ct", 24);
        comm.addProperty("cv", 4747474);
        comm.addProperty("platform", "yqq.json");
        comm.addProperty("uin", uin);
        comm.addProperty("format", "json");
        comm.addProperty("inCharset", "utf-8");
        comm.addProperty("outCharset", "utf-8");
        comm.addProperty("notice", 0);
        comm.addProperty("need_new_code", 1);
        if (cookies.containsKey("qm_keyst")) {
            comm.addProperty("authst", cookies.get("qm_keyst"));
        }

        JsonObject param = new JsonObject();
        param.addProperty("songMid", mid);
        param.addProperty("crypt", 0);
        param.addProperty("lrc_t", 0);
        param.addProperty("qrc", 0);
        param.addProperty("qrc_t", 0);
        param.addProperty("trans", 1);
        param.addProperty("trans_t", 0);
        param.addProperty("roma", 0);
        param.addProperty("roma_t", 0);
        param.addProperty("type", 1);

        JsonObject req = new JsonObject();
        req.addProperty("module", "music.musichallSong.PlayLyricInfo");
        req.addProperty("method", "GetPlayLyricInfo");
        req.add("param", param);

        JsonObject payload = new JsonObject();
        payload.add("comm", comm);
        payload.add("req_0", req);

        Resp r = postJson(MUSICU, payload.toString(), cookieHeaders(cookies));
        if (DEBUG) QQMusicBox.LOG.info("[QQMusic][lyrics] {}", abbreviate(r.text()));
        JsonObject body = r.json();
        if (body == null) return new LyricsData("", "");
        JsonObject data = dig(body, "req_0", "data");
        if (data == null) data = dig(body, "data");
        if (data == null) return new LyricsData("", "");

        String lrc = decodeLyric(str(data, "lyric"));
        String trans = decodeLyric(str(data, "trans"));
        return new LyricsData(lrc, trans);
    }

    /**
     * QQ returns the lyric sheet base64 encoded; the encrypted QRC variant is hex and cannot be
     * used without the 3DES key, so it is treated as "no lyrics".
     */
    private static String decodeLyric(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        if (!s.contains("[") && s.matches("(?s)[A-Za-z0-9+/=\\s]{40,}")) {
            try {
                byte[] decoded = java.util.Base64.getDecoder().decode(s.replaceAll("\\s", ""));
                s = new String(decoded, StandardCharsets.UTF_8);
            } catch (Exception ignored) {
                // not base64 after all
            }
        }
        if (!s.contains("[")) return "";
        return unescape(s);
    }

    private static final boolean DEBUG = System.getProperty("qqmusic.debug") != null;

    private static String abbreviate(String s) {
        return s.length() <= 600 ? s : s.substring(0, 600) + "…";
    }

    /** QQ escapes the lyric text as HTML entities. */
    private static String unescape(String s) {
        if (s == null || s.isEmpty()) return "";
        String out = s.replace("&apos;", "'")
                .replace("&quot;", "\"")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&");
        Matcher m = Pattern.compile("&#(\\d+);").matcher(out);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(out, last, m.start());
            try {
                sb.append((char) Integer.parseInt(m.group(1)));
            } catch (Exception ignored) {
            }
            last = m.end();
        }
        sb.append(out.substring(last));
        return sb.toString().replaceAll("<[^>]+>", "").trim();
    }

    public static final class JsonResult {
        public final JsonObject body;
        public final List<String> setCookies;

        JsonResult(JsonObject body, List<String> setCookies) {
            this.body = body;
            this.setCookies = setCookies;
        }
    }

    /** POSTs a ready-made payload to musicu with a custom user agent (the mobile app flow needs it). */
    public static JsonResult postMusicu(JsonObject payload, String userAgent, Map<String, String> cookies)
            throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(MUSICU))
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                .header("User-Agent", userAgent == null ? UA : userAgent)
                .header("Content-Type", "application/json;charset=utf-8")
                .header("Referer", "https://y.qq.com/")
                .header("Origin", "https://y.qq.com");
        String cookie = cookieHeader(cookies);
        if (!cookie.isEmpty()) b.header("Cookie", cookie);
        Resp r = send(b);
        if (DEBUG) QQMusicBox.LOG.info("[QQMusic][musicu{}] {}", userAgent == null ? "" : "-android", abbreviate(r.text()));
        return new JsonResult(r.json(), r.setCookies);
    }

    /** Simple GET used by the login helpers. */
    public static Resp httpGet(String url, Map<String, String> headers) throws IOException, InterruptedException {
        return get(url, headers);
    }

    /** Simple JSON POST used by the login helpers. */
    public static Resp httpPostJson(String url, String body, Map<String, String> headers)
            throws IOException, InterruptedException {
        return postJson(url, body, headers);
    }

    // ================================================================== json helpers

    static JsonObject dig(JsonObject root, String... path) {
        JsonObject cur = root;
        for (String key : path) {
            if (cur == null || !cur.has(key) || !cur.get(key).isJsonObject()) return null;
            cur = cur.getAsJsonObject(key);
        }
        return cur;
    }

    private static String str(JsonObject o, String key) {
        if (o == null || !o.has(key)) return "";
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull()) return "";
        if (el.isJsonPrimitive()) return el.getAsString();
        return "";
    }

    private static String stripTags(String s) {
        return s == null ? "" : s.replaceAll("<[^>]+>", "").trim();
    }

    static {
        QQMusicBox.LOG.debug("[QQMusic] api client ready");
    }
}
