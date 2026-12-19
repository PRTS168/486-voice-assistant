package org.voice486.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通用 HTTP 原语：让模型直接访问任意公开 HTTP API / 网页，而不是为每个网站预先做一个工具。
 * 安全限制：仅 http/https，禁止本机/局域网/链路本地/元数据地址（防 SSRF），限制重定向次数、体积与超时。
 */
public class NetOps {
    private static final int MAX_BODY_OUT = 6000;
    private static final int MAX_RESP_BYTES = 200 * 1024;
    private static final int MAX_REQ_BYTES = 200 * 1024;

    private static Tools.Out ok(String t) {
        Tools.Out o = new Tools.Out();
        o.ok = true;
        o.text = t;
        return o;
    }

    private static Tools.Out fail(String t) {
        Tools.Out o = new Tools.Out();
        o.ok = false;
        o.text = t;
        return o;
    }

    /** 校验 URL 并阻止访问本机、局域网、链路本地和云元数据地址（尽力防护；DNS rebinding 残余风险由连接阶段兜底超时/限制）。 */
    public static String validatePublicUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return "网址为空";
        if (!s.toLowerCase(Locale.ROOT).startsWith("http://") && !s.toLowerCase(Locale.ROOT).startsWith("https://"))
            s = "https://" + s;
        URL u;
        try {
            u = new URL(s);
        } catch (Exception e) {
            return "网址格式不正确";
        }
        String proto = u.getProtocol() == null ? "" : u.getProtocol().toLowerCase(Locale.ROOT);
        if (!"http".equals(proto) && !"https".equals(proto)) return "只支持 http / https 网址";
        String host = u.getHost();
        if (host == null || host.trim().isEmpty()) return "网址缺少主机名";
        host = host.toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")
                || host.equals("metadata") || host.equals("metadata.google.internal"))
            return "出于安全考虑，禁止访问本机或内网地址";
        if (u.getUserInfo() != null && !u.getUserInfo().isEmpty()) return "网址不能包含用户名密码";
        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            for (InetAddress a : addrs) {
                if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress())
                    return "出于安全考虑，禁止访问本机或内网地址";
                byte[] b = a.getAddress();
                if (b != null && b.length == 4) {
                    int f = b[0] & 0xff, sec = b[1] & 0xff;
                    if (f == 100 && sec >= 64 && sec <= 127) return "出于安全考虑，禁止访问内网保留地址";
                }
                if (a instanceof Inet6Address && b != null && b.length == 16) {
                    int first = b[0] & 0xff;
                    if ((first & 0xfe) == 0xfc) return "出于安全考虑，禁止访问内网 IPv6 地址";
                }
            }
        } catch (Exception e) {
            // DNS 解析失败时交给连接阶段报错
        }
        return null;
    }

    private static String normalizeUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (!s.toLowerCase(Locale.ROOT).startsWith("http://") && !s.toLowerCase(Locale.ROOT).startsWith("https://")) s = "https://" + s;
        return s;
    }

    private static String getHeader(HttpURLConnection conn, String name) {
        try {
            return conn.getHeaderField(name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String stripHtml(String html) {
        if (html == null) return "";
        String s = html;
        try {
            s = s.replaceAll("(?is)<script[^>]*>.*?</script>", " ");
            s = s.replaceAll("(?is)<style[^>]*>.*?</style>", " ");
            s = s.replaceAll("(?is)<noscript[^>]*>.*?</noscript>", " ");
            s = s.replaceAll("(?is)<!--.*?-->", " ");
            s = s.replaceAll("(?i)<br\\s*/?>", "\n");
            s = s.replaceAll("(?i)</(p|div|li|tr|h[1-6]|section|article|header|footer)>", "\n");
            s = s.replaceAll("(?s)<[^>]+>", " ");
            s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'");
            s = s.replaceAll("&#x([0-9a-fA-F]{1,5});", " ");
            s = s.replaceAll("&#(\\d{1,5});", " ");
            s = s.replaceAll("[ \\t\\x0B\\f\\r]+", " ");
            s = s.replaceAll("\\n\\s*\\n+", "\n");
            s = s.replaceAll(" *\\n *", "\n");
            return s.trim();
        } catch (Throwable t) {
            return html;
        }
    }

    private static byte[] readStream(InputStream in, int maxBytes, boolean[] truncated) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n, total = 0;
        while ((n = in.read(buf)) > 0) {
            if (Chat.isCancelRequested()) throw new InterruptedIOException("用户已取消任务");
            if (total + n > maxBytes) {
                bos.write(buf, 0, Math.max(0, maxBytes - total));
                truncated[0] = true;
                break;
            }
            bos.write(buf, 0, n);
            total += n;
        }
        return bos.toByteArray();
    }

    private static final Pattern P_CHARSET = Pattern.compile("(?i)charset\\s*=\\s*\"?([^\";\\s]+)");

    private static String decodeBody(byte[] data, String contentType) {
        if (data == null || data.length == 0) return "";
        Charset cs = StandardCharsets.UTF_8;
        if (contentType != null) {
            Matcher m = P_CHARSET.matcher(contentType);
            if (m.find()) {
                try { cs = Charset.forName(m.group(1).trim()); } catch (Exception ignored) {}
            }
        }
        int off = 0;
        if (data.length >= 3 && (data[0] & 0xff) == 0xEF && (data[1] & 0xff) == 0xBB && (data[2] & 0xff) == 0xBF) off = 3;
        try {
            return new String(data, off, data.length - off, cs);
        } catch (Exception e) {
            return new String(data, off, data.length - off, StandardCharsets.UTF_8);
        }
    }

    private static boolean sensitiveHeader(String k) {
        if (k == null) return false;
        String l = k.toLowerCase(Locale.ROOT);
        return l.equals("authorization") || l.equals("proxy-authorization") || l.equals("cookie")
                || l.equals("cookie2") || l.equals("x-api-key") || l.equals("api-key") || l.equals("x-auth-token");
    }

    private static boolean sameOrigin(String a, String b) {
        try {
            URL ua = new URL(a), ub = new URL(b);
            return ua.getProtocol().equalsIgnoreCase(ub.getProtocol())
                    && ua.getHost().equalsIgnoreCase(ub.getHost())
                    && effectivePort(ua) == effectivePort(ub);
        } catch (Exception e) {
            return false;
        }
    }

    private static int effectivePort(URL u) {
        return u.getPort() > 0 ? u.getPort() : ("https".equalsIgnoreCase(u.getProtocol()) ? 443 : 80);
    }

    public static Tools.Out request(Context c, JSONObject a) {
        if (a == null) a = new JSONObject();
        String rawUrl = a.optString("url", "").trim();
        if (rawUrl.isEmpty()) return fail("请求失败：url 不能为空");
        String method = a.optString("method", "GET").trim().toUpperCase(Locale.ROOT);
        if (!method.matches("GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS")) return fail("请求失败：不支持的 method " + method);
        String body = a.optString("body", "");
        boolean rawFmt = "raw".equalsIgnoreCase(a.optString("format", "text"));
        int timeoutSec = Math.max(3, Math.min(45, a.optInt("timeout_sec", 15)));
        int maxOut = Math.max(300, Math.min(12000, a.optInt("max_chars", MAX_BODY_OUT)));
        JSONObject extra = new JSONObject();
        Object hObj = a.opt("headers");
        if (hObj != null && hObj != JSONObject.NULL) {
            try {
                JSONObject parsed;
                if (hObj instanceof JSONObject) parsed = (JSONObject) hObj;
                else parsed = new JSONObject(String.valueOf(hObj).trim());
                Iterator<String> it = parsed.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String lk = k.toLowerCase(Locale.ROOT);
                    if (k.trim().isEmpty() || lk.equals("host") || lk.equals("content-length") || lk.equals("connection")) continue;
                    Object v = parsed.opt(k);
                    if (v != null && v != JSONObject.NULL) extra.put(k.trim(), String.valueOf(v));
                }
            } catch (Exception e) {
                return fail("请求失败：headers 必须是 JSON 对象字符串");
            }
        }
        if (body != null && body.getBytes(StandardCharsets.UTF_8).length > MAX_REQ_BYTES) return fail("请求失败：body 超过 200KB 限制");
        if (("GET".equals(method) || "HEAD".equals(method)) && body != null && !body.isEmpty())
            return fail("请求失败：" + method + " 不能携带请求体 body，请改用 POST 或清空 body");
        String currentUrl = normalizeUrl(rawUrl);
        String originUrl = currentUrl;
        String curMethod = method;
        String curBody = body;
        HttpURLConnection conn = null;
        try {
            for (int hop = 0; hop <= 3; hop++) {
                if (Chat.isCancelRequested()) return fail("请求失败：用户已取消任务");
                String bad = validatePublicUrl(currentUrl);
                if (bad != null) return fail("请求失败：" + bad);
                boolean crossOrigin = hop > 0 && !sameOrigin(originUrl, currentUrl);
                conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                Chat.trackConn(conn);
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(Math.min(10000, timeoutSec * 1000));
                conn.setReadTimeout(timeoutSec * 1000);
                conn.setRequestMethod(curMethod);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) 486Agent/0.71");
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6");
                boolean hasCt = false;
                try {
                    Iterator<String> it = extra.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        // 跨域重定向时剥除鉴权/Cookie 等敏感头，避免把凭据转交给新源
                        if (crossOrigin && sensitiveHeader(k)) continue;
                        if ("content-type".equalsIgnoreCase(k)) hasCt = true;
                        conn.setRequestProperty(k, extra.optString(k, ""));
                    }
                } catch (Exception ignored) {
                }
                boolean sendsBody = curBody != null && !curBody.isEmpty() && !"GET".equals(curMethod) && !"HEAD".equals(curMethod);
                if (sendsBody) {
                    conn.setDoOutput(true);
                    if (!hasCt) {
                        String t = curBody.trim();
                        conn.setRequestProperty("Content-Type", (t.startsWith("{") || t.startsWith("[")) ? "application/json; charset=utf-8" : "text/plain; charset=utf-8");
                    }
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(curBody.getBytes(StandardCharsets.UTF_8));
                    }
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = getHeader(conn, "Location");
                    Chat.untrackConn(conn);
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.trim().isEmpty()) return fail("请求失败：HTTP " + code + " 重定向缺少 Location");
                    currentUrl = new URL(new URL(currentUrl), loc.trim()).toString();
                    if (hop == 3) return fail("请求失败：重定向次数超过 3 次");
                    if (code == 303 || ((code == 301 || code == 302) && !"GET".equals(curMethod) && !"HEAD".equals(curMethod))) {
                        curMethod = "GET";
                        curBody = "";
                    }
                    continue;
                }
                boolean[] truncated = {false};
                InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                byte[] rawBytes = readStream(is, MAX_RESP_BYTES, truncated);
                String ct = getHeader(conn, "Content-Type");
                if (ct == null) ct = "";
                String text = decodeBody(rawBytes, ct);
                if (!rawFmt && (ct.toLowerCase(Locale.ROOT).contains("text/html") || text.trim().startsWith("<!DOCTYPE") || text.trim().startsWith("<html"))) {
                    text = stripHtml(text);
                }
                if (text.length() > maxOut) {
                    text = text.substring(0, maxOut);
                    truncated[0] = true;
                }
                String head = "HTTP " + code + (ct.isEmpty() ? "" : " · " + ct) + (truncated[0] ? " · 内容已截断" : "");
                if (code >= 200 && code < 300) {
                    return ok(head + "\n\n" + text);
                }
                String errText = text.length() > 600 ? text.substring(0, 600) + "…" : text;
                return fail("请求失败 " + head + (errText.trim().isEmpty() ? "" : "\n" + errText.trim()));
            }
            return fail("请求失败：重定向处理异常");
        } catch (Exception e) {
            if (Chat.isCancelRequested()) return fail("请求失败：用户已取消任务");
            if (e instanceof java.net.SocketTimeoutException || e instanceof InterruptedIOException) return fail("请求失败：读取响应超时或已中断（" + e.getClass().getSimpleName() + "）");
            return fail("请求失败：" + e.getClass().getSimpleName() + " " + (e.getMessage() == null ? "" : e.getMessage()));
        } finally {
            if (conn != null) {
                Chat.untrackConn(conn);
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }
}