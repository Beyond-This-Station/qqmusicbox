package com.qqmusicbox.server;

import com.google.gson.JsonObject;
import com.qqmusicbox.QQMusicBox;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * WeChat web-QR login for QQ Music.
 * <p>
 * Accounts created with WeChat must authorise through {@code open.weixin.qq.com} and exchange the
 * resulting code for a real music key; the QQ-Music-app scan only yields a management-scoped token
 * that can read playlists but cannot fetch play URLs.
 */
public final class WxLogin {

    private static final String APPID = "wx48db31d50e334801";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final Pattern UUID = Pattern.compile("qrconnect\\?uuid=([A-Za-z0-9]{8,})");

    private WxLogin() {
    }

    public static final class Qr {
        public final String uuid;
        public final byte[] png;

        Qr(String uuid, byte[] png) {
            this.uuid = uuid;
            this.png = png;
        }
    }

    public static final class Poll {
        public final int code;          // 408 waiting, 404 scanned, 405 confirmed, 403 cancelled, 402 expired
        public final String wxCode;

        Poll(int code, String wxCode) {
            this.code = code;
            this.wxCode = wxCode == null ? "" : wxCode;
        }
    }

    public static Qr createQr() throws Exception {
        String redirect = URLEncoder.encode(
                "https://y.qq.com/portal/wx_redirect.html?login_type=2&surl=https://y.qq.com/",
                StandardCharsets.UTF_8);
        String url = "https://open.weixin.qq.com/connect/qrconnect?appid=" + APPID
                + "&redirect_uri=" + redirect
                + "&response_type=code&scope=snsapi_login&state=STATE";
        QqApi.Resp page = QqApi.httpGet(url, Map.of("Referer", "https://y.qq.com/", "User-Agent", UA));
        String html = page.text();
        Matcher m = UUID.matcher(html);
        if (!m.find()) throw new IllegalStateException("微信二维码页面里没有 uuid");
        String uuid = m.group(1);

        QqApi.Resp img = QqApi.httpGet("https://open.weixin.qq.com/connect/qrcode/" + uuid,
                Map.of("Referer", "https://open.weixin.qq.com/", "User-Agent", UA));
        return new Qr(uuid, toPng(img.body));
    }

    public static Poll poll(String uuid) throws Exception {
        String url = "https://long.open.weixin.qq.com/connect/l/qrconnect?uuid=" + uuid + "&_=" + System.currentTimeMillis();
        QqApi.Resp r = QqApi.httpGet(url, Map.of("Referer", "https://open.weixin.qq.com/", "User-Agent", UA));
        String body = r.text();
        int code = 0;
        Matcher c = Pattern.compile("wx_errcode=(\\d+)").matcher(body);
        if (c.find()) code = Integer.parseInt(c.group(1));
        String wxCode = "";
        Matcher w = Pattern.compile("wx_code='([^']*)'").matcher(body);
        if (w.find()) wxCode = w.group(1);
        return new Poll(code, wxCode);
    }

    /** Exchanges the WeChat OAuth code for the real QQ Music cookies. */
    public static Map<String, String> exchange(String wxCode) throws Exception {
        JsonObject comm = new JsonObject();
        comm.addProperty("ct", 24);
        comm.addProperty("cv", 4747474);
        comm.addProperty("platform", "yqq.json");
        comm.addProperty("uin", "0");
        comm.addProperty("format", "json");
        comm.addProperty("inCharset", "utf-8");
        comm.addProperty("outCharset", "utf-8");
        comm.addProperty("notice", 0);
        comm.addProperty("need_new_code", 1);
        comm.addProperty("tmeLoginType", 1);

        JsonObject param = new JsonObject();
        param.addProperty("code", wxCode);
        param.addProperty("strAppid", APPID);

        JsonObject req = new JsonObject();
        req.addProperty("module", "music.login.LoginServer");
        req.addProperty("method", "Login");
        req.add("param", param);

        JsonObject payload = new JsonObject();
        payload.add("comm", comm);
        payload.add("req_0", req);

        QqApi.Resp r = QqApi.httpPostJson("https://u.y.qq.com/cgi-bin/musicu.fcg", payload.toString(),
                Map.of("Referer", "https://y.qq.com/", "Origin", "https://y.qq.com", "User-Agent", UA));
        Map<String, String> cookies = new LinkedHashMap<>();
        QqApi.mergeSetCookies(cookies, r.setCookies);

        JsonObject body = r.json();
        if (body != null) {
            JsonObject data = QqApi.dig(body, "req_0", "data");
            if (data != null) {
                String key = data.has("musickey") ? data.get("musickey").getAsString() : "";
                String uin = data.has("musicid") ? data.get("musicid").getAsString() : "";
                if (!key.isEmpty()) {
                    cookies.put("qm_keyst", key);
                    cookies.put("qqmusic_key", key);
                }
                if (!uin.isEmpty() && !"0".equals(uin)) {
                    cookies.put("uin", QqApi.digitsOnly(uin));
                    cookies.put("qqmusic_uin", QqApi.digitsOnly(uin));
                }
            }
        }
        String key = cookies.getOrDefault("qm_keyst", cookies.getOrDefault("qqmusic_key", ""));
        if (key.length() < 20) {
            QQMusicBox.LOG.warn("[QQMusic] 微信换票失败: {}", r.text());
            return null;
        }
        cookies.put("tmeLoginType", "1");
        cookies.computeIfAbsent("qqmusic_key", k -> key);
        cookies.computeIfAbsent("qm_keyst", k -> key);
        cookies.put("guid", QqApi.stableGuid(cookies.getOrDefault("uin", wxCode)));
        return cookies;
    }

    /** The WeChat QR endpoint answers with a JPEG; the client renders PNG only. */
    private static byte[] toPng(byte[] image) {
        if (image.length > 4 && (image[0] & 0xFF) == 0x89 && image[1] == 'P') {
            return image;                                  // already PNG
        }
        try {
            BufferedImage bi = ImageIO.read(new ByteArrayInputStream(image));
            if (bi == null) return image;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(bi, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            QQMusicBox.LOG.warn("[QQMusic] 微信二维码转 PNG 失败: {}", e.toString());
            return image;
        }
    }
}
