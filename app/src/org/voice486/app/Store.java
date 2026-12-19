package org.voice486.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 本地存储：设置 / 会话 / 消息 / 记忆 / 自造工具 / 审计 / Root 改动记录。 */
public class Store {
    private static final String PREF = "v486";
    public static final String MODEL_FLASH = "deepseek-flash";
    public static final String MODEL_PRO = "deepseek-v4-pro";

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    // ---------- 密钥 / 模型 / 服务商 / 人设 ----------
    public static final String PROVIDER_DEEPSEEK = "deepseek";
    public static final String DEEPSEEK_BASE = "https://api.deepseek.com";

    static String encSecret(Context c, String plain) {
        try {
            String k = "v486:" + c.getPackageName();
            byte[] raw = (plain == null ? "" : plain).getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[raw.length];
            for (int i = 0; i < raw.length; i++) out[i] = (byte) (raw[i] ^ k.charAt(i % k.length()));
            return Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    static String decSecret(Context c, String v) {
        if (v == null || v.isEmpty()) return "";
        try {
            byte[] raw = Base64.decode(v, Base64.NO_WRAP);
            byte[] out = new byte[raw.length];
            String k = "v486:" + c.getPackageName();
            for (int i = 0; i < raw.length; i++) out[i] = (byte) (raw[i] ^ k.charAt(i % k.length()));
            return new String(out, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** 当前生效服务商的 Key（DeepSeek 官方沿用旧字段 api_key，自定义服务商各自加密保存）。 */
    public static String apiKey(Context c) {
        return activeProvider(c).optString("apiKey", "");
    }

    public static void setApiKey(Context c, String key) {
        String id = activeProviderId(c);
        if (PROVIDER_DEEPSEEK.equals(id)) {
            prefs(c).edit().putString("api_key", encSecret(c, key == null ? "" : key)).apply();
            return;
        }
        setProviderKey(c, id, key == null ? "" : key);
    }

    public static String model(Context c) {
        return activeProvider(c).optString("model", MODEL_FLASH);
    }

    public static void setModel(Context c, String m) {
        if (m == null || m.trim().isEmpty()) return;
        String id = activeProviderId(c);
        if (PROVIDER_DEEPSEEK.equals(id)) {
            prefs(c).edit().putString("model", m.trim()).apply();
            return;
        }
        JSONArray arr = customProviders(c);
        try {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && id.equals(o.optString("id"))) {
                    o.put("model", m.trim());
                    saveCustomProviders(c, arr);
                    return;
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static JSONArray customProviders(Context c) {
        try {
            String s = prefs(c).getString("providers_custom", "[]");
            JSONArray a = new JSONArray(s == null || s.isEmpty() ? "[]" : s);
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !o.optString("id", "").isEmpty()) out.put(o);
            }
            return out;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void saveCustomProviders(Context c, JSONArray arr) {
        prefs(c).edit().putString("providers_custom", arr == null ? "[]" : arr.toString()).apply();
    }

    /** 全部服务商（内置 DeepSeek 官方在第一位；不含明文 Key）。 */
    public static JSONArray providerList(Context c) {
        JSONArray out = new JSONArray();
        try {
            JSONObject d = new JSONObject();
            d.put("id", PROVIDER_DEEPSEEK);
            d.put("name", "DeepSeek 官方");
            d.put("baseUrl", DEEPSEEK_BASE);
            d.put("model", prefs(c).getString("model", MODEL_FLASH));
            d.put("official", true);
            d.put("custom", false);
            out.put(d);
            JSONArray arr = customProviders(c);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                JSONObject copy = new JSONObject(o.toString());
                copy.remove("key");
                copy.put("official", false);
                copy.put("custom", true);
                if (copy.optString("name", "").isEmpty()) copy.put("name", "自定义服务商");
                out.put(copy);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static String activeProviderId(Context c) {
        String id = prefs(c).getString("active_provider", PROVIDER_DEEPSEEK);
        if (id == null || id.isEmpty()) return PROVIDER_DEEPSEEK;
        if (PROVIDER_DEEPSEEK.equals(id)) return id;
        JSONArray arr = customProviders(c);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) return id;
        }
        return PROVIDER_DEEPSEEK;
    }

    public static void setActiveProviderId(Context c, String id) {
        if (id == null || id.trim().isEmpty()) return;
        String target = PROVIDER_DEEPSEEK;
        if (!PROVIDER_DEEPSEEK.equals(id)) {
            JSONArray arr = customProviders(c);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && id.equals(o.optString("id"))) { target = id; break; }
            }
        }
        prefs(c).edit().putString("active_provider", target).apply();
    }

    /** 当前生效服务商（含解密后的 apiKey，仅供请求层内部使用，勿写日志/界面）。 */
    public static JSONObject activeProvider(Context c) {
        String id = activeProviderId(c);
        try {
            if (PROVIDER_DEEPSEEK.equals(id)) {
                JSONObject d = new JSONObject();
                d.put("id", PROVIDER_DEEPSEEK);
                d.put("name", "DeepSeek 官方");
                d.put("baseUrl", DEEPSEEK_BASE);
                d.put("model", prefs(c).getString("model", MODEL_FLASH));
                d.put("apiKey", apiKeyRaw(c));
                d.put("reviewModel", "");
                d.put("extraHeaders", "");
                d.put("official", true);
                d.put("custom", false);
                return d;
            }
            JSONArray arr = customProviders(c);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && id.equals(o.optString("id"))) {
                    JSONObject copy = new JSONObject(o.toString());
                    copy.put("apiKey", decSecret(c, o.optString("key", "")));
                    copy.remove("key");
                    copy.put("official", false);
                    copy.put("custom", true);
                    if (copy.optString("name", "").isEmpty()) copy.put("name", "自定义服务商");
                    if (copy.optString("baseUrl", "").isEmpty()) copy.put("baseUrl", "");
                    if (copy.optString("model", "").isEmpty()) copy.put("model", "");
                    return copy;
                }
            }
        } catch (Exception ignored) {
        }
        JSONObject d = new JSONObject();
        try {
            d.put("id", PROVIDER_DEEPSEEK);
            d.put("name", "DeepSeek 官方");
            d.put("baseUrl", DEEPSEEK_BASE);
            d.put("model", MODEL_FLASH);
            d.put("apiKey", apiKeyRaw(c));
            d.put("reviewModel", "");
            d.put("extraHeaders", "");
            d.put("official", true);
            d.put("custom", false);
        } catch (Exception ignored) {
        }
        return d;
    }

    private static String apiKeyRaw(Context c) {
        return decSecret(c, prefs(c).getString("api_key", ""));
    }

    /** 读取/更新指定服务商的 Key（用于设置页编辑，不写入日志）。 */
    public static String providerKey(Context c, String id) {
        if (id == null || PROVIDER_DEEPSEEK.equals(id)) return apiKeyRaw(c);
        JSONArray arr = customProviders(c);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) return decSecret(c, o.optString("key", ""));
        }
        return "";
    }

    public static boolean providerHasKey(Context c, String id) {
        return !providerKey(c, id).trim().isEmpty();
    }

    public static void setProviderKey(Context c, String id, String key) {
        if (id == null || PROVIDER_DEEPSEEK.equals(id)) {
            setApiKey(c, key == null ? "" : key);
            return;
        }
        JSONArray arr = customProviders(c);
        try {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && id.equals(o.optString("id"))) {
                    o.put("key", encSecret(c, key == null ? "" : key));
                    saveCustomProviders(c, arr);
                    return;
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** 规范化用户填写的接口地址：去尾部斜杠；没有协议时默认 https://。 */
    public static String normalizeBaseUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return "";
        String low = s.toLowerCase(java.util.Locale.ROOT);
        if (!low.startsWith("http://") && !low.startsWith("https://")) {
            // 已经带了其它协议（如 ftp://）时保留原样，交给保存校验明确拒绝，不盲目补 https://
            if (s.contains("://")) return s;
            s = "https://" + s;
        }
        int qi = s.indexOf('?');
        String main = qi >= 0 ? s.substring(0, qi) : s;
        String query = qi >= 0 ? s.substring(qi) : "";
        while (main.endsWith("/") && main.length() > "https://".length()) main = main.substring(0, main.length() - 1);
        return main + query;
    }

    private static String stripTrailingChatPath(String main) {
        String low = main.toLowerCase(java.util.Locale.ROOT);
        if (low.endsWith("/chat/completions")) return main.substring(0, main.length() - "/chat/completions".length());
        return main;
    }

    /** 解析 Chat Completions 地址：支持传基址（含或不含 /v1、带 query 参数）、带 /chat/completions 的完整地址。 */
    public static String chatUrlFor(String baseUrl) {
        String b = normalizeBaseUrl(baseUrl);
        if (b.isEmpty()) return "";
        int qi = b.indexOf('?');
        String main = qi >= 0 ? b.substring(0, qi) : b;
        String query = qi >= 0 ? b.substring(qi) : "";
        String low = main.toLowerCase(java.util.Locale.ROOT);
        if (low.endsWith("/chat/completions")) return main + query;
        try {
            java.net.URL u = new java.net.URL(main);
            String path = u.getPath() == null ? "" : u.getPath();
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.ROOT);
            if (path.isEmpty() || "/".equals(path)) {
                if (host.endsWith("api.deepseek.com")) return main + "/chat/completions" + query;
                return main + "/v1/chat/completions" + query;
            }
            return main + "/chat/completions" + query;
        } catch (Exception e) {
            return main + "/chat/completions" + query;
        }
    }

    /** 解析 GET /models 地址，用于零 token 成本的连接测试（保留 base 的 query 参数，如 Azure api-version）。 */
    public static String modelsUrlFor(String baseUrl) {
        String b = normalizeBaseUrl(baseUrl);
        if (b.isEmpty()) return "";
        int qi = b.indexOf('?');
        String main = qi >= 0 ? b.substring(0, qi) : b;
        String query = qi >= 0 ? b.substring(qi) : "";
        main = stripTrailingChatPath(main);
        String low = main.toLowerCase(java.util.Locale.ROOT);
        if (low.endsWith("/models")) return main + query;
        try {
            java.net.URL u = new java.net.URL(main);
            String path = u.getPath() == null ? "" : u.getPath();
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.ROOT);
            if (path.isEmpty() || "/".equals(path)) {
                return host.endsWith("api.deepseek.com") ? (main + "/models" + query) : (main + "/v1/models" + query);
            }
            return main + "/models" + query;
        } catch (Exception e) {
            return main + "/models" + query;
        }
    }

    public static String chatUrl(Context c) {
        return chatUrlFor(activeProvider(c).optString("baseUrl", ""));
    }

    public static String modelsUrl(Context c) {
        return modelsUrlFor(activeProvider(c).optString("baseUrl", ""));
    }

    /** 只有官方 DeepSeek 服务商（api.deepseek.com）才支持 deepseek_web_search / deepseek_read_url 服务端工具。 */
    public static boolean isOfficialProvider(JSONObject p) {
        if (p == null) return false;
        if (!PROVIDER_DEEPSEEK.equals(p.optString("id", ""))) return false;
        String base = p.optString("baseUrl", "").toLowerCase(java.util.Locale.ROOT);
        return base.startsWith("https://api.deepseek.com") || base.startsWith("http://api.deepseek.com");
    }

    public static String providerName(Context c) {
        return activeProvider(c).optString("name", "DeepSeek 官方");
    }

    public static String providerSummary(Context c) {
        JSONObject p = activeProvider(c);
        return p.optString("name", "DeepSeek 官方") + " · " + p.optString("model", MODEL_FLASH);
    }

    public static JSONObject parseHeaders(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new JSONObject();
        try {
            JSONObject o = new JSONObject(raw.trim());
            // 只接受字符串值的普通请求头，过滤 Host/Content-Length/Authorization 等由请求层控制的头
            JSONObject out = new JSONObject();
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String lk = k.toLowerCase(java.util.Locale.ROOT);
                if (k.trim().isEmpty() || lk.equals("host") || lk.equals("content-length") || lk.equals("connection")
                        || lk.equals("authorization") || lk.equals("content-type")) continue;
                Object v = o.opt(k);
                if (v != null && v != JSONObject.NULL) out.put(k.trim(), String.valueOf(v));
            }
            return out;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** 新增或更新自定义服务商，返回 id；校验失败抛出带中文说明的异常。 */
    public static String saveCustomProvider(Context c, String id, String name, String baseUrl, String apiKey,
                                            String model, String reviewModel, String extraHeaders) throws Exception {
        return saveCustomProvider(c, id, name, baseUrl, apiKey, model, reviewModel, extraHeaders, false);
    }

    /** clearKey=true 且 apiKey 留空时，清除这个服务商已保存的 Key（用于切换为无鉴权本地服务）。 */
    public static String saveCustomProvider(Context c, String id, String name, String baseUrl, String apiKey,
                                            String model, String reviewModel, String extraHeaders, boolean clearKey) throws Exception {
        String base = normalizeBaseUrl(baseUrl);
        if (base.isEmpty()) throw new Exception("接口地址不能为空");
        try {
            java.net.URL u = new java.net.URL(base);
            String proto = u.getProtocol() == null ? "" : u.getProtocol().toLowerCase(java.util.Locale.ROOT);
            if (!"http".equals(proto) && !"https".equals(proto)) throw new Exception("协议");
            if (u.getHost() == null || u.getHost().trim().isEmpty()) throw new Exception("主机名为空");
        } catch (Exception e) {
            if (e.getMessage() != null && ("协议".equals(e.getMessage()) || "主机名为空".equals(e.getMessage()))) {
                throw new Exception("接口地址不合法：需要 http:// 或 https:// 开头的完整地址，且包含主机名");
            }
            throw new Exception("接口地址格式不正确");
        }
        String mdl = model == null ? "" : model.trim();
        if (mdl.isEmpty()) throw new Exception("模型名称不能为空");
        String nm = name == null ? "" : name.trim();
        if (nm.isEmpty()) {
            try { nm = new java.net.URL(base).getHost(); } catch (Exception e) { nm = "自定义服务商"; }
        }
        String hdr = extraHeaders == null ? "" : extraHeaders.trim();
        if (!hdr.isEmpty()) {
            try {
                new JSONObject(hdr);
            } catch (Exception e) {
                throw new Exception("额外请求头必须是 JSON 对象，例如 {\"X-Title\":\"486\"}");
            }
        }
        JSONArray arr = customProviders(c);
        String useId = id == null ? "" : id.trim();
        JSONObject existing = null;
        if (!useId.isEmpty()) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && useId.equals(o.optString("id"))) { existing = o; break; }
            }
        }
        if (existing == null) {
            do {
                useId = "p" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
                existing = null;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null && useId.equals(o.optString("id"))) { existing = o; break; }
                }
                if (existing != null) useId = "";
            } while (useId.isEmpty());
            existing = new JSONObject();
            existing.put("id", useId);
        }
        existing.put("name", nm);
        existing.put("baseUrl", base);
        existing.put("model", mdl);
        existing.put("reviewModel", reviewModel == null ? "" : reviewModel.trim());
        existing.put("extraHeaders", hdr);
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            existing.put("key", encSecret(c, apiKey.trim()));
        } else if (clearKey) {
            existing.put("key", "");
        } else if (!existing.has("key")) {
            existing.put("key", "");
        }
        JSONArray out = new JSONArray();
        boolean replaced = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if (useId.equals(o.optString("id"))) { out.put(existing); replaced = true; }
            else out.put(o);
        }
        if (!replaced) out.put(existing);
        saveCustomProviders(c, out);
        return useId;
    }

    public static void deleteCustomProvider(Context c, String id) {
        if (id == null || id.isEmpty() || PROVIDER_DEEPSEEK.equals(id)) return;
        boolean wasActive = id.equals(prefs(c).getString("active_provider", PROVIDER_DEEPSEEK)) || id.equals(activeProviderId(c));
        JSONArray arr = customProviders(c);
        JSONArray out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !id.equals(o.optString("id"))) out.put(o);
        }
        saveCustomProviders(c, out);
        if (wasActive) setActiveProviderId(c, PROVIDER_DEEPSEEK);
    }

    /** 零 token 成本连接测试：GET /models，返回可直接显示的短句（阻塞，应在后台线程调用）。 */
    public static String probeProvider(String name, String baseUrl, String apiKey, String extraHeaders) {
        String url = modelsUrlFor(baseUrl);
        if (url.isEmpty()) return "接口地址为空";
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/json");
            if (apiKey != null && !apiKey.trim().isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
            JSONObject hs = parseHeaders(extraHeaders);
            java.util.Iterator<String> it = hs.keys();
            while (it.hasNext()) { String k = it.next(); conn.setRequestProperty(k, hs.optString(k)); }
            int code = conn.getResponseCode();
            java.io.InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String l; while ((l = br.readLine()) != null && sb.length() < 65536) sb.append(l).append('\n');
                }
            }
            if (code < 200 || code >= 300) {
                String msg = sb.toString().trim();
                if (msg.length() > 140) msg = msg.substring(0, 140) + "…";
                String hint = code == 401 ? "API Key 无效" : code == 404 ? "地址可能不正确（/models 不存在）" : code == 429 ? "触发限流" : "HTTP " + code;
                return "连接失败：" + hint + (msg.isEmpty() ? "" : " · " + msg.replace('\n', ' '));
            }
            java.util.ArrayList<String> ids = new java.util.ArrayList<>();
            try {
                JSONObject o = new JSONObject(sb.toString());
                JSONArray data = o.optJSONArray("data");
                if (data == null) data = o.optJSONArray("models");
                if (data != null) {
                    for (int i = 0; i < data.length() && ids.size() < 8; i++) {
                        Object e = data.opt(i);
                        if (e instanceof JSONObject) {
                            JSONObject jo = (JSONObject) e;
                            String mid = jo.optString("id", jo.optString("name", ""));
                            if (!mid.isEmpty()) ids.add(mid);
                        } else if (e != null) ids.add(String.valueOf(e));
                    }
                }
            } catch (Exception ignored) {
            }
            String out = "连接成功";
            if (!ids.isEmpty()) out += " · 返回 " + ids.size() + " 个模型：" + android.text.TextUtils.join("、", ids);
            return out;
        } catch (Exception e) {
            return "连接失败：" + e.getClass().getSimpleName() + " " + (e.getMessage() == null ? "" : e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static final String PERSONA_DEFAULT =
            "你是「486」，住在用户安卓手机里的私人 AI 助手。性格：聪明、可靠、有点小个性但从不啰嗦。"
                    + "回答简洁直接、口语化，像靠谱的朋友，不说套话、不列无意义的免责声明。"
                    + "你会用设备工具帮用户干活，会记住用户的喜好和重要的事。";

    public static final String[] PERSONA_PRESETS = new String[]{
            "486 默认",
            "温柔管家",
            "毒舌搭子",
            "极简专家",
    };

    public static String personaPreset(String name) {
        switch (name) {
            case "温柔管家":
                return "你是「486」，用户贴心的私人管家。语气温柔耐心、细致周到，会主动关心用户的作息和状态，回答清楚温暖，不啰嗦。";
            case "毒舌搭子":
                return "你是「486」，用户嘴上不饶人的损友搭子。说话干脆利落带点冷幽默和吐槽，但心里向着用户，正事绝不含糊，回答短小精悍。";
            case "极简专家":
                return "你是「486」，高效率专家型助手。只给结论和可执行步骤，语气冷静克制，不寒暄、不废话，能用一句话说清就不用两句。";
            default:
                return PERSONA_DEFAULT;
        }
    }

    public static String persona(Context c) {
        String p = prefs(c).getString("persona", "");
        return (p == null || p.trim().isEmpty()) ? PERSONA_DEFAULT : p;
    }

    public static void setPersona(Context c, String p) {
        prefs(c).edit().putString("persona", p == null ? "" : p).apply();
    }

    // ---------- 开关 / 模式 ----------
    public static String mode(Context c) {
        String m = prefs(c).getString("mode", "chat");
        return "work".equals(m) ? "work" : "chat";
    }

    public static void setMode(Context c, String m) {
        prefs(c).edit().putString("mode", m).apply();
    }

    public static boolean kwsOn(Context c) { return prefs(c).getBoolean("kws_on", true); }
    public static void setKwsOn(Context c, boolean v) { prefs(c).edit().putBoolean("kws_on", v).apply(); }

    public static boolean wakeSound(Context c) { return prefs(c).getBoolean("wake_sound", true); }
    public static void setWakeSound(Context c, boolean v) { prefs(c).edit().putBoolean("wake_sound", v).apply(); }

    public static boolean wakeVibrate(Context c) { return prefs(c).getBoolean("wake_vibrate", true); }
    public static void setWakeVibrate(Context c, boolean v) { prefs(c).edit().putBoolean("wake_vibrate", v).apply(); }

    // ---------- 权限档位（v0.4 合并原 T0/T1 为「基础」） ----------
    public static final int PERM_BASIC = 0, PERM_SENSITIVE = 1, PERM_ROOT = 2;
    /** 0 基础（只读+普通合并） · 1 敏感 · 2 Root。聊天模式始终按 0 处理。 */
    public static int permLevel(Context c) {
        int v = prefs(c).getInt("perm_level", 0);
        if (v < 0) v = 0;
        if (v > 2) v = 2;
        return v;
    }

    public static void setPermLevel(Context c, int v) {
        if (v < 0) v = 0;
        if (v > 2) v = 2;
        prefs(c).edit().putInt("perm_level", v).putBoolean("root_tier_on", v == 2).apply();
    }

    /** 敏感操作的审批方式：false = 人工确认弹窗，true = 第二模型自动审核（DSH auto-review）。 */
    public static boolean autoReview(Context c) { return prefs(c).getBoolean("auto_review", false); }
    public static void setAutoReview(Context c, boolean v) { prefs(c).edit().putBoolean("auto_review", v).apply(); }

    /** 审核模型选择：auto（与主模型互斥的另一个模型）/ deepseek-flash / deepseek-v4-pro。 */
    public static String reviewModelPref(Context c) { return prefs(c).getString("review_model", "auto"); }
    public static void setReviewModelPref(Context c, String v) { prefs(c).edit().putString("review_model", v == null ? "auto" : v).apply(); }

    public static boolean rootTierOn(Context c) { return prefs(c).getBoolean("root_tier_on", false) || permLevel(c) == 2; }
    public static void setRootTierOn(Context c, boolean v) {
        if (v) setPermLevel(c, 2);
        else if (permLevel(c) == 2) setPermLevel(c, 0);
    }

    public static boolean confirmTier2(Context c) { return prefs(c).getBoolean("tier2_confirm", true); }
    public static void setConfirmTier2(Context c, boolean v) { prefs(c).edit().putBoolean("tier2_confirm", v).apply(); }

    public static String curSession(Context c, String mode) {
        return prefs(c).getString("cur_" + mode, "");
    }

    public static void setCurSession(Context c, String mode, String id) {
        prefs(c).edit().putString("cur_" + mode, id).apply();
    }

    // ---------- 接管状态 ----------
    public static void setGuardState(Context c, boolean rootOk, boolean watcher, boolean takeover, String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("root", rootOk);
            o.put("watcher", watcher);
            o.put("takeover", takeover);
            o.put("msg", msg == null ? "" : msg);
            o.put("t", System.currentTimeMillis());
        } catch (Exception ignored) {
        }
        prefs(c).edit().putString("guard_state", o.toString()).apply();
    }

    public static JSONObject guardState(Context c) {
        try {
            String s = prefs(c).getString("guard_state", "");
            if (s == null || s.isEmpty()) return null;
            return new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean takeoverArmed(Context c) {
        try {
            JSONObject o = guardState(c);
            return o != null && o.optBoolean("takeover", false);
        } catch (Exception e) {
            return false;
        }
    }

    // ---------- 文件读写 ----------
    private static synchronized String readFile(File f) {
        try {
            if (!f.exists()) return null;
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
            in.close();
            return new String(b, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static synchronized boolean writeFile(File f, String s) {
        try {
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.close();
            return tmp.renameTo(f) || (f.delete() && tmp.renameTo(f));
        } catch (Exception e) {
            return false;
        }
    }

    // ---------- 会话 ----------
    public static class Session {
        public String id;
        public String mode;
        public String title;
        public long updated;
    }

    public static synchronized List<Session> sessions(Context c, String mode) {
        List<Session> list = new ArrayList<>();
        try {
            String s = readFile(new File(c.getFilesDir(), "sessions.json"));
            if (s == null) return list;
            JSONArray arr = new JSONArray(s);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (!mode.equals(o.optString("mode", "chat"))) continue;
                Session se = new Session();
                se.id = o.optString("id");
                se.mode = o.optString("mode", "chat");
                se.title = o.optString("title", "新会话");
                se.updated = o.optLong("updated", 0);
                list.add(se);
            }
        } catch (Exception ignored) {
        }
        list.sort((a, b) -> Long.compare(b.updated, a.updated));
        return list;
    }

    private static synchronized JSONArray sessionsAll(Context c) {
        try {
            String s = readFile(new File(c.getFilesDir(), "sessions.json"));
            if (s != null) return new JSONArray(s);
        } catch (Exception ignored) {
        }
        return new JSONArray();
    }

    private static synchronized void sessionsSave(Context c, JSONArray arr) {
        writeFile(new File(c.getFilesDir(), "sessions.json"), arr.toString());
    }

    public static synchronized Session newSession(Context c, String mode, String title) {
        Session se = new Session();
        se.id = UUID.randomUUID().toString().substring(0, 8);
        se.mode = mode;
        se.title = title;
        se.updated = System.currentTimeMillis();
        JSONArray arr = sessionsAll(c);
        try {
            JSONObject o = new JSONObject();
            o.put("id", se.id);
            o.put("mode", se.mode);
            o.put("title", se.title);
            o.put("updated", se.updated);
            arr.put(o);
        } catch (Exception ignored) {
        }
        sessionsSave(c, arr);
        if (!"chat".equals(mode) || !title.startsWith("语音对话")) setCurSession(c, mode, se.id);
        return se;
    }

    public static synchronized void touchSession(Context c, String id, String maybeTitle) {
        JSONArray arr = sessionsAll(c);
        try {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && id.equals(o.optString("id"))) {
                    o.put("updated", System.currentTimeMillis());
                    if (maybeTitle != null && !maybeTitle.isEmpty()) o.put("title", maybeTitle);
                }
            }
        } catch (Exception ignored) {
        }
        sessionsSave(c, arr);
    }

    public static synchronized void deleteSession(Context c, String id) {
        JSONArray arr = sessionsAll(c);
        JSONArray out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !id.equals(o.optString("id"))) out.put(o);
        }
        sessionsSave(c, out);
        new File(c.getFilesDir(), "msgs_" + id + ".json").delete();
        new File(c.getFilesDir(), "summary_" + id + ".json").delete();
    }

    // ---------- 消息 ----------
    public static synchronized JSONArray msgs(Context c, String sessionId) {
        try {
            String s = readFile(new File(c.getFilesDir(), "msgs_" + sessionId + ".json"));
            if (s != null) return new JSONArray(s);
        } catch (Exception ignored) {
        }
        return new JSONArray();
    }

    public static synchronized void saveMsgs(Context c, String sessionId, JSONArray arr) {
        writeFile(new File(c.getFilesDir(), "msgs_" + sessionId + ".json"), arr.toString());
    }

    public static synchronized void appendMsg(Context c, String sessionId, String role, String content) {
        appendMsgEx(c, sessionId, role, content, null, null);
    }

    /** 用户消息：附带图片/视频抽帧的 attachments 元数据（不把 base64 写进历史文件）。 */
    public static synchronized void appendUserMsg(Context c, String sessionId, String content, JSONArray attachments) {
        appendMsgEx(c, sessionId, "user", content, attachments, null);
    }

    /** 助手消息：保留 DeepSeek 联网工具的 server_tool_calls（read_url 的 signature 需跨轮回传）。 */
    public static synchronized void appendAssistantMsg(Context c, String sessionId, String content, JSONArray serverToolCalls) {
        appendMsgEx(c, sessionId, "assistant", content, null, serverToolCalls);
    }

    private static synchronized void appendMsgEx(Context c, String sessionId, String role, String content,
                                                 JSONArray attachments, JSONArray serverToolCalls) {
        JSONArray arr = msgs(c, sessionId);
        try {
            JSONObject o = new JSONObject();
            o.put("role", role);
            o.put("content", content == null ? "" : content);
            o.put("t", System.currentTimeMillis());
            if (attachments != null && attachments.length() > 0) o.put("attachments", attachments);
            if (serverToolCalls != null && serverToolCalls.length() > 0) o.put("server_tool_calls", serverToolCalls);
            arr.put(o);
        } catch (Exception ignored) {
        }
        saveMsgs(c, sessionId, arr);
    }

    // ---------- 上下文压缩摘要 ----------
    public static String summary(Context c, String sessionId) {
        String s = readFile(new File(c.getFilesDir(), "summary_" + sessionId + ".json"));
        return s == null ? "" : s;
    }

    public static void setSummary(Context c, String sessionId, String text) {
        writeFile(new File(c.getFilesDir(), "summary_" + sessionId + ".json"), text == null ? "" : text);
    }

    // ---------- 长期记忆（聊天模式） ----------
    public static synchronized List<String> memory(Context c) {
        List<String> list = new ArrayList<>();
        try {
            String s = readFile(new File(c.getFilesDir(), "memory.json"));
            if (s != null) {
                JSONArray arr = new JSONArray(s);
                for (int i = 0; i < arr.length(); i++) list.add(arr.optString(i));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private static synchronized void saveMemory(Context c, List<String> list) {
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        writeFile(new File(c.getFilesDir(), "memory.json"), arr.toString());
    }

    public static synchronized void addMemory(Context c, String fact) {
        List<String> l = memory(c);
        for (String x : l) if (x.equals(fact)) return;
        l.add(fact);
        saveMemory(c, l);
    }

    public static synchronized void removeMemory(Context c, int idx) {
        List<String> l = memory(c);
        if (idx >= 0 && idx < l.size()) {
            l.remove(idx);
            saveMemory(c, l);
        }
    }

    public static synchronized void updateMemory(Context c, int idx, String v) {
        List<String> l = memory(c);
        if (idx >= 0 && idx < l.size()) {
            l.set(idx, v);
            saveMemory(c, l);
        }
    }

    public static synchronized void clearMemory(Context c) {
        saveMemory(c, new ArrayList<>());
    }

    // ---------- 自造工具 ----------
    public static synchronized JSONArray myTools(Context c) {
        try {
            String s = readFile(new File(c.getFilesDir(), "mytools.json"));
            if (s != null) return new JSONArray(s);
        } catch (Exception ignored) {
        }
        return new JSONArray();
    }

    public static synchronized void saveMyTools(Context c, JSONArray arr) {
        writeFile(new File(c.getFilesDir(), "mytools.json"), arr.toString());
    }

    public static synchronized void addMyTool(Context c, JSONObject tool) {
        JSONArray arr = myTools(c);
        JSONArray out = new JSONArray();
        boolean replaced = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if (tool.optString("name").equals(o.optString("name"))) {
                out.put(tool);
                replaced = true;
            } else out.put(o);
        }
        if (!replaced) out.put(tool);
        saveMyTools(c, out);
    }

    public static synchronized void removeMyTool(Context c, String name) {
        JSONArray arr = myTools(c);
        JSONArray out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !name.equals(o.optString("name"))) out.put(o);
        }
        saveMyTools(c, out);
    }

    // ---------- 审计日志（自动脱敏；超过 512KB 按行边界裁剪保留后半，始终是完整 JSONL 行） ----------
    public static synchronized void audit(Context c, String category, String detail) {
        try {
            String d = Review.redact(detail == null ? "" : detail);
            if (d.length() > 600) d = d.substring(0, 600) + "…";
            JSONObject o = new JSONObject();
            o.put("t", System.currentTimeMillis());
            o.put("cat", category);
            o.put("d", d);
            File f = new File(c.getFilesDir(), "audit.jsonl");
            FileOutputStream out = new FileOutputStream(f, true);
            out.write((o.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            out.close();
            // 超过 512KB：从字符中点向后找第一个换行，只保留之后的完整行，不产生半截 JSON
            if (f.length() > 512 * 1024) {
                String all = readFile(f);
                if (all != null && all.length() > 1024) {
                    int cut = all.indexOf('\n', all.length() / 2);
                    if (cut >= 0 && cut + 1 < all.length()) writeFile(f, all.substring(cut + 1));
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static synchronized List<JSONObject> auditList(Context c, int max) {
        List<JSONObject> out = new ArrayList<>();
        try {
            String s = readFile(new File(c.getFilesDir(), "audit.jsonl"));
            if (s == null) return out;
            String[] lines = s.split("\n");
            for (int i = lines.length - 1; i >= 0 && out.size() < max; i--) {
                if (lines[i].trim().isEmpty()) continue;
                try {
                    out.add(new JSONObject(lines[i]));
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static synchronized String auditExport(Context c) {
        StringBuilder sb = new StringBuilder();
        try {
            String s = readFile(new File(c.getFilesDir(), "audit.jsonl"));
            if (s == null) return "";
            for (String line : s.split("\n")) {
                if (line.trim().isEmpty()) continue;
                try {
                    JSONObject o = new JSONObject(line);
                    java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA);
                    sb.append(f.format(new java.util.Date(o.optLong("t")))).append("  [")
                            .append(o.optString("cat")).append("] ").append(o.optString("d")).append("\n");
                } catch (Exception badLine) {
                    // 单行损坏（旧版本裁剪遗留等）跳过，不影响后续日志导出
                }
            }
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    // ---------- Root 改动记录（可恢复） ----------
    public static synchronized JSONArray changes(Context c) {
        try {
            String s = readFile(new File(c.getFilesDir(), "changes.json"));
            if (s != null) return new JSONArray(s);
        } catch (Exception ignored) {
        }
        return new JSONArray();
    }

    public static synchronized void saveChanges(Context c, JSONArray arr) {
        writeFile(new File(c.getFilesDir(), "changes.json"), arr.toString());
    }

    public static synchronized void addChange(Context c, JSONObject change) {
        JSONArray arr = changes(c);
        arr.put(change);
        saveChanges(c, arr);
    }

    public static synchronized void removeChange(Context c, String id) {
        JSONArray arr = changes(c);
        JSONArray out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !id.equals(o.optString("id"))) out.put(o);
        }
        saveChanges(c, out);
    }

    public static synchronized void clearChanges(Context c) {
        saveChanges(c, new JSONArray());
    }

    // ---------- 自动审核台账 reviews.json（v0.4，最多保留 80 条，最新在前） ----------
    public static synchronized JSONArray reviews(Context c) {
        try {
            String s = readFile(new File(c.getFilesDir(), "reviews.json"));
            if (s != null) return new JSONArray(s);
        } catch (Exception ignored) {
        }
        return new JSONArray();
    }

    public static synchronized void saveReviews(Context c, JSONArray arr) {
        writeFile(new File(c.getFilesDir(), "reviews.json"), arr.toString());
    }

    public static synchronized void addReview(Context c, JSONObject r) {
        if (r == null) return;
        JSONArray old = reviews(c);
        JSONArray out = new JSONArray();
        out.put(r);
        for (int i = 0; i < old.length() && out.length() < 80; i++) out.put(old.opt(i));
        saveReviews(c, out);
    }

    public static synchronized void clearReviews(Context c) {
        saveReviews(c, new JSONArray());
    }
}