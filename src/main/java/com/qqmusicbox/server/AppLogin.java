package com.qqmusicbox.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.qqmusicbox.QQMusicBox;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * "Scan with the QQ Music app" login.
 * <p>
 * QQ Music only reports the scan state over an MQTT 5 push channel
 * ({@code wss://mu.y.qq.com/ws/handshake}); the polling CGI always answers "waiting". This class
 * implements the tiny slice of MQTT needed (CONNECT / SUBSCRIBE / PUBLISH / PUBACK / PINGREQ) on
 * top of the JDK WebSocket client, so no extra dependency is required.
 */
public final class AppLogin {

    private static final String MQTT_HOST = "wss://mu.y.qq.com";
    private static final int KEEPALIVE = 45;
    private static final int TTL_MS = 300_000;
    private static final int MAX_REDIRECTS = 3;

    private AppLogin() {
    }

    public static final class Qr {
        public final String id;
        public final byte[] png;

        Qr(String id, byte[] png) {
            this.id = id;
            this.png = png;
        }
    }

    /** 801 waiting / 802 scanned / 200 ok / 800 expired / 803 cancelled / 500 failed */
    public static final class Session implements WebSocket.Listener {
        public volatile int code = 801;
        public volatile String message = "等待 QQ 音乐 App 扫码";
        volatile String tempUin = "";
        volatile String tempKey = "";
        final Map<String, String> tempCookies = new LinkedHashMap<>();

        private final String qrcodeId;
        private final long createdAt = System.currentTimeMillis();
        private final ByteBuffer heap = ByteBuffer.allocate(1 << 16);
        private byte[] pending = new byte[0];
        private WebSocket socket;
        private int packetId = 1;
        private int redirects;
        private volatile boolean closed;
        private volatile boolean exchanging;
        private Thread pinger;

        Session(String qrcodeId) {
            this.qrcodeId = qrcodeId;
        }

        boolean expired() {
            if (System.currentTimeMillis() - createdAt > TTL_MS && (code == 801 || code == 802)) {
                code = 800;
                message = "二维码已过期，请重新扫码";
            }
            return closed || code == 200 || code == 800 || code == 803 || code == 500;
        }

        public void close() {
            closed = true;
            if (pinger != null) pinger.interrupt();
            WebSocket s = socket;
            socket = null;
            if (s != null) {
                try {
                    s.sendBinary(ByteBuffer.wrap(new byte[]{(byte) 0xE0, 0x00}), true);
                } catch (Exception ignored) {
                }
                try {
                    s.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
                } catch (Exception ignored) {
                }
                try {
                    s.abort();
                } catch (Exception ignored) {
                }
            }
        }

        private void fail(String stage, String msg) {
            if (code == 200 || code == 800 || code == 803) return;
            code = 500;
            message = msg + "（" + stage + "）";
            QQMusicBox.LOG.warn("[QQMusic] App 扫码失败 {}: {}", stage, msg);
            close();
        }

        // ---------------------------------------------------------------- websocket callbacks

        @Override
        public void onOpen(WebSocket webSocket) {
            this.socket = webSocket;
            QQMusicBox.LOG.info("[QQMusic] MQTT 连接已建立");
            try {
                webSocket.sendBinary(ByteBuffer.wrap(connectPacket()), true);
            } catch (Exception e) {
                fail("connect", "扫码通道发送握手失败: " + e);
            }
            webSocket.request(Long.MAX_VALUE);
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            byte[] merged = new byte[pending.length + chunk.length];
            System.arraycopy(pending, 0, merged, 0, pending.length);
            System.arraycopy(chunk, 0, merged, pending.length, chunk.length);
            try {
                int offset = 0;
                while (offset < merged.length) {
                    int[] len = decodeVarInt(merged, offset + 1);
                    if (len == null) break;
                    int bodyStart = offset + 1 + len[1];
                    int bodyEnd = bodyStart + len[0];
                    if (bodyEnd > merged.length) break;
                    handlePacket(merged[offset], merged, bodyStart, bodyEnd);
                    offset = bodyEnd;
                }
                byte[] rest = new byte[merged.length - offset];
                System.arraycopy(merged, offset, rest, 0, rest.length);
                pending = rest;
            } catch (Exception e) {
                fail("decode", "扫码消息解析失败: " + e);
            }
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            fail("socket", "扫码通道出错: " + error);
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            if (!closed && (code == 801 || code == 802)) {
                fail("closed", "扫码通道被关闭(" + statusCode + ")");
            }
            return null;
        }

        // ---------------------------------------------------------------- mqtt packets

        private void handlePacket(byte first, byte[] buf, int start, int end) {
            int type = (first >> 4) & 0x0F;
            if (type == 2) {                    // CONNACK
                int reason = end > start + 1 ? buf[start + 1] & 0xFF : 0;
                QQMusicBox.LOG.info("[QQMusic] MQTT CONNACK reason={}", reason);
                if (reason == 0) {
                    send(subscribePacket("management.qrcode_login/" + qrcodeId));
                    startPing();
                } else if ((reason == 156 || reason == 157) && end > start + 2) {
                    String ref = readServerReference(buf, start + 2, end);
                    QQMusicBox.LOG.info("[QQMusic] 扫码通道重定向 reason={} ref={}", reason, ref);
                    if (ref == null || redirects++ >= MAX_REDIRECTS) {
                        fail("connack", "扫码通道重定向失败(reason=" + reason + ")");
                        return;
                    }
                    WebSocket old = socket;
                    socket = null;
                    if (old != null) {
                        try {
                            old.abort();
                        } catch (Exception ignored) {
                        }
                    }
                    open(MQTT_HOST + "/ws/handshake/" + ref);
                } else {
                    fail("connack", "扫码通道拒绝连接(" + reason + ")");
                }
            } else if (type == 3) {             // PUBLISH
                int[] lp = readString(buf, start);
                if (lp == null) return;
                int cursor = lp[0];             // lp[0] = offset after the topic, lp[1] = topic value
                int qos = (first >> 1) & 0x03;
                int pid = 0;
                if (qos > 0) {
                    pid = ((buf[cursor] & 0xFF) << 8) | (buf[cursor + 1] & 0xFF);
                    cursor += 2;
                }
                int[] plen = decodeVarInt(buf, cursor);
                if (plen == null) return;
                int propStart = cursor + plen[1];
                int propEnd = propStart + plen[0];
                Map<String, String> props = readUserProperties(buf, propStart, propEnd);
                String payload = new String(buf, propEnd, end - propEnd, StandardCharsets.UTF_8);
                QQMusicBox.LOG.info("[QQMusic] App 扫码推送: type={} props={} payload={}B",
                        props.get("type"), props.keySet(), payload.length());
                if (qos == 1 && pid > 0) {
                    send(new byte[]{0x40, 0x02, (byte) (pid >> 8), (byte) pid});
                }
                onPublish(props.get("type"), payload);
            } else if (type == 9) {             // SUBACK
                int[] plen = decodeVarInt(buf, start + 2);
                if (plen != null) {
                    int rc = buf[start + 2 + plen[1] + plen[0]] & 0xFF;
                    QQMusicBox.LOG.info("[QQMusic] MQTT SUBACK rc={}", rc);
                    if (rc >= 0x80) fail("suback", "扫码通道拒绝订阅(" + rc + ")");
                }
            } else {
                QQMusicBox.LOG.info("[QQMusic] MQTT 其它报文 type={}", type);
            }
        }

        private void onPublish(String type, String payload) {
            if (type == null) return;
            switch (type) {
                case "scanned":
                    if (code == 801) {
                        code = 802;
                        message = "已扫码，请在 QQ 音乐 App 里点确认";
                    }
                    break;
                case "timeout":
                    code = 800;
                    message = "二维码已过期，请重新扫码";
                    close();
                    break;
                case "canceled":
                    code = 803;
                    message = "已在 App 里取消登录";
                    close();
                    break;
                case "cookies":
                    if (exchanging || code == 200) return;
                    exchanging = true;
                    parseCookies(payload);
                    break;
                default:
                    break;
            }
        }

        private void parseCookies(String payload) {
            try {
                JsonObject o = JsonParser.parseString(payload).getAsJsonObject();
                if (o.has("cookies") && o.get("cookies").isJsonObject()) {
                    JsonObject c = o.getAsJsonObject("cookies");
                    for (String k : c.keySet()) {
                        JsonElement v = c.get(k);
                        if (v.isJsonObject() && v.getAsJsonObject().has("value")) {
                            tempCookies.put(k, v.getAsJsonObject().get("value").getAsString());
                        }
                    }
                }
                if (o.has("uin")) tempUin = o.get("uin").getAsString();
                if (o.has("musickey")) tempKey = o.get("musickey").getAsString();
                if (tempKey.isEmpty()) {
                    tempKey = tempCookies.getOrDefault("qqmusic_key", tempCookies.getOrDefault("qm_keyst", ""));
                }
                if (tempUin.isEmpty()) {
                    tempUin = tempCookies.getOrDefault("qqmusic_uin", tempCookies.getOrDefault("uin", ""));
                }
                QQMusicBox.LOG.info("[QQMusic] 扫码凭证: uin={} keyLen={} cookies={}",
                        QqApi.digitsOnly(tempUin), tempKey.length(), tempCookies.keySet());
                code = 200;
                message = "登录成功";
            } catch (Exception e) {
                fail("cookies", "扫码确认消息解析失败: " + e);
            }
        }

        private void startPing() {
            Thread t = new Thread(() -> {
                while (!closed && socket != null) {
                    try {
                        Thread.sleep((KEEPALIVE / 2) * 1000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    send(new byte[]{(byte) 0xC0, 0x00});
                }
            }, "QQMusic-MQTT-Ping");
            t.setDaemon(true);
            pinger = t;
            t.start();
        }

        private void send(byte[] data) {
            WebSocket s = socket;
            if (s == null) return;
            try {
                s.sendBinary(ByteBuffer.wrap(data), true);
            } catch (Exception ignored) {
            }
        }

        private void open(String url) {
            try {
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build()
                        .newWebSocketBuilder()
                        .subprotocols("mqtt")
                        .connectTimeout(Duration.ofSeconds(20))
                        .buildAsync(URI.create(url), this);
            } catch (Exception e) {
                fail("open", "无法连接扫码通道: " + e);
            }
        }

        // ---------------------------------------------------------------- mqtt encoding

        private byte[] connectPacket() {
            String clientId = System.currentTimeMillis() + String.valueOf(1000 + new SecureRandom().nextInt(9000));
            byte[] props = concat(
                    property((byte) 0x15, str("pass")),
                    userProperty("tmeAppID", "qqmusic"),
                    userProperty("business", "management"),
                    userProperty("hashTag", qrcodeId),
                    userProperty("clientTag", "management.user"),
                    userProperty("userID", qrcodeId));
            byte[] body = concat(str("MQTT"), new byte[]{5, 0x02, (byte) (KEEPALIVE >> 8), (byte) KEEPALIVE},
                    varInt(props.length), props, str(clientId));
            return frame(0x10, body);
        }

        private byte[] subscribePacket(String topic) {
            byte[] props = concat(userProperty("authorization", "tmelogin"), userProperty("pubsub", "unicast"));
            int pid = packetId++;
            byte[] body = concat(new byte[]{(byte) (pid >> 8), (byte) pid}, varInt(props.length), props,
                    str(topic), new byte[]{0x00});
            return frame(0x82, body);
        }

        private static byte[] frame(int first, byte[] body) {
            return concat(new byte[]{(byte) first}, varInt(body.length), body);
        }

        private static byte[] property(byte id, byte[] value) {
            return concat(new byte[]{id}, value);
        }

        private static byte[] userProperty(String key, String value) {
            return concat(new byte[]{0x26}, str(key), str(value));
        }

        private static byte[] str(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            return concat(new byte[]{(byte) (b.length >> 8), (byte) b.length}, b);
        }

        private static byte[] varInt(int value) {
            byte[] out = new byte[4];
            int i = 0;
            do {
                int b = value % 128;
                value /= 128;
                if (value > 0) b |= 0x80;
                out[i++] = (byte) b;
            } while (value > 0 && i < 4);
            byte[] r = new byte[i];
            System.arraycopy(out, 0, r, 0, i);
            return r;
        }

        private static byte[] concat(byte[]... parts) {
            int n = 0;
            for (byte[] p : parts) n += p.length;
            byte[] out = new byte[n];
            int o = 0;
            for (byte[] p : parts) {
                System.arraycopy(p, 0, out, o, p.length);
                o += p.length;
            }
            return out;
        }

        /** @return {value, nextOffset} */
        private static int[] decodeVarInt(byte[] data, int offset) {
            int value = 0;
            int mult = 1;
            for (int i = 0; i < 4; i++) {
                if (offset + i >= data.length) return null;
                int b = data[offset + i] & 0xFF;
                value += (b & 0x7F) * mult;
                if ((b & 0x80) == 0) return new int[]{value, i + 1};
                mult *= 128;
            }
            return null;
        }

        private static int[] readString(byte[] data, int offset) {
            if (offset + 2 > data.length) return null;
            int len = ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
            if (offset + 2 + len > data.length) return null;
            return new int[]{offset + 2 + len, offset + 2};  // {nextOffset, valueOffset}
        }

        private static Map<String, String> readUserProperties(byte[] buf, int start, int end) {
            Map<String, String> out = new LinkedHashMap<>();
            int p = start;
            while (p < end) {
                int id = buf[p] & 0xFF;
                p++;
                if (id == 0x26) {                        // user property: key + value
                    int[] k = readString(buf, p);
                    if (k == null) break;
                    String key = new String(buf, k[1], k[0] - k[1], StandardCharsets.UTF_8);
                    int[] v = readString(buf, k[0]);
                    if (v == null) break;
                    String val = new String(buf, v[1], v[0] - v[1], StandardCharsets.UTF_8);
                    out.put(key, val);
                    p = v[0];
                } else if (id == 0x03 || id == 0x08 || id == 0x09 || id == 0x12 || id == 0x15
                        || id == 0x16 || id == 0x1A || id == 0x1C || id == 0x1F) {
                    int[] s = readString(buf, p);        // length prefixed string / binary
                    if (s == null) break;
                    p = s[0];
                } else if (id == 0x01 || id == 0x17 || id == 0x19 || id == 0x24
                        || id == 0x25 || id == 0x28 || id == 0x29 || id == 0x2A) {
                    p += 1;
                } else if (id == 0x13 || id == 0x21 || id == 0x22 || id == 0x23) {
                    p += 2;
                } else if (id == 0x02 || id == 0x11 || id == 0x18 || id == 0x27) {
                    p += 4;
                } else if (id == 0x0B) {                 // subscription identifier (varint)
                    int[] v = decodeVarInt(buf, p);
                    if (v == null) break;
                    p += v[1];
                } else {
                    break;
                }
            }
            return out;
        }

        private static String readServerReference(byte[] buf, int propsStart, int end) {
            int[] len = decodeVarInt(buf, propsStart);
            if (len == null) return null;
            int p = propsStart + len[1];
            int propsEnd = Math.min(end, p + len[0]);
            while (p < propsEnd) {
                int id = buf[p] & 0xFF;
                p++;
                if (id == 0x1C) {                       // Server Reference
                    int[] v = readString(buf, p);
                    if (v == null) return null;
                    return new String(buf, v[1], v[0] - v[1], StandardCharsets.UTF_8);
                } else if (id == 0x26) {                // user property: two strings
                    int[] k = readString(buf, p);
                    if (k == null) return null;
                    int[] v = readString(buf, k[0]);
                    if (v == null) return null;
                    p = v[0];
                } else if (id == 0x03 || id == 0x08 || id == 0x09 || id == 0x12 || id == 0x15
                        || id == 0x16 || id == 0x1A || id == 0x1F) {
                    int[] s = readString(buf, p);       // length prefixed string / binary
                    if (s == null) return null;
                    p = s[0];
                } else if (id == 0x01 || id == 0x17 || id == 0x19 || id == 0x24
                        || id == 0x25 || id == 0x28 || id == 0x29 || id == 0x2A) {
                    p += 1;
                } else if (id == 0x13 || id == 0x21 || id == 0x22 || id == 0x23) {
                    p += 2;
                } else if (id == 0x02 || id == 0x11 || id == 0x18 || id == 0x27) {
                    p += 4;
                } else if (id == 0x0B) {                // subscription identifier (varint)
                    int[] v = decodeVarInt(buf, p);
                    if (v == null) return null;
                    p += v[1];
                } else {
                    QQMusicBox.LOG.warn("[QQMusic] 未知 MQTT 属性 0x{}", Integer.toHexString(id));
                    return null;
                }
            }
            return null;
        }
    }

    // ================================================================== public api

    /** Creates a QR code that the QQ Music mobile app can scan. */
    public static Qr createQr(String guid) throws Exception {
        JsonObject payload = new JsonObject();
        payload.add("comm", androidComm("0", "", guid));
        JsonObject req = new JsonObject();
        req.addProperty("module", "music.login.LoginServer");
        req.addProperty("method", "CreateQRCode");
        JsonObject param = new JsonObject();
        param.addProperty("tmeAppID", "qqmusic");
        req.add("param", param);
        payload.add("req_0", req);

        JsonObject body = QqApi.postMusicu(payload, ANDROID_UA, Map.of()).body;
        JsonObject data = QqApi.dig(body, "req_0", "data");
        if (data == null) throw new IllegalStateException("创建二维码失败: " + body);
        String id = data.has("qrcodeID") ? data.get("qrcodeID").getAsString() : "";
        if (id.isEmpty()) throw new IllegalStateException("二维码响应没有 qrcodeID: " + body);
        String b64 = data.has("qrcode") ? data.get("qrcode").getAsString() : "";
        b64 = b64.replaceFirst("^data:image/[a-z]+;base64,", "");
        byte[] png = Base64.getDecoder().decode(b64);
        return new Qr(id, png);
    }

    public static Session openSession(String qrcodeId) {
        Session s = new Session(qrcodeId);
        s.open(MQTT_HOST + "/ws/handshake");
        return s;
    }

    /**
     * Exchanges the one-time key from the push message for real credentials.
     *
     * @return the cookie map to persist, or null when QQ refused
     */
    public static Map<String, String> exchange(Session session, String guid) throws Exception {
        // The key from the push is a one-time ticket: it must be exchanged for the real key,
        // using it directly makes QQ answer 1000 (not logged in).
        String key = session.tempKey;
        String uin = QqApi.digitsOnly(session.tempUin);
        if (key.isEmpty() || "0".equals(uin)) return null;

        JsonObject payload = new JsonObject();
        JsonObject comm = androidComm(uin, key, guid);
        comm.addProperty("tmeLoginType", 6);          // required by LoginServer/Login
        payload.add("comm", comm);
        JsonObject req = new JsonObject();
        req.addProperty("module", "music.login.LoginServer");
        req.addProperty("method", "Login");
        JsonObject param = new JsonObject();
        param.addProperty("musicid", Long.parseLong(uin));
        param.addProperty("qrCodeID", session.qrcodeId);
        param.addProperty("token", key);
        req.add("param", param);
        payload.add("req_0", req);

        Map<String, String> cookies = new LinkedHashMap<>(session.tempCookies);
        QqApi.JsonResult res = QqApi.postMusicu(payload, ANDROID_UA, cookies);
        if (res.setCookies != null) QqApi.mergeSetCookies(cookies, res.setCookies);
        JsonObject body = res.body;
        if (body == null) return null;
        JsonObject data = QqApi.dig(body, "req_0", "data");
        if (data == null) return null;

        String realKey = data.has("musickey") ? data.get("musickey").getAsString() : "";
        String realUin = data.has("musicid") ? data.get("musicid").getAsString() : uin;
        if (realKey.isEmpty()) {
            QQMusicBox.LOG.warn("[QQMusic] App 扫码换票失败: {}", body);
            return null;
        }
        cookies.put("uin", QqApi.digitsOnly(realUin));
        cookies.put("qqmusic_uin", QqApi.digitsOnly(realUin));
        cookies.put("qm_keyst", realKey);
        cookies.put("qqmusic_key", realKey);
        cookies.put("musickey", realKey);
        cookies.put("tmeLoginType", "6");
        cookies.put("guid", guid);
        return cookies;
    }

    private static final String ANDROID_UA = "QQMusic 20090008(android 14)";

    private static JsonObject androidComm(String uin, String authst, String guid) {
        JsonObject comm = new JsonObject();
        comm.addProperty("ct", 11);
        comm.addProperty("cv", 20090008);
        comm.addProperty("v", 20090008);
        comm.addProperty("chid", "10003505");
        comm.addProperty("tmeAppID", "qqmusic");
        comm.addProperty("guid", guid);
        if (!"0".equals(uin)) comm.addProperty("qq", uin);
        if (!authst.isEmpty()) comm.addProperty("authst", authst);
        return comm;
    }

    private static void unusedPlatformAndroid() {
    }
}
