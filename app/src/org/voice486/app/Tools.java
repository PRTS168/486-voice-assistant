package org.voice486.app;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraManager;
import android.location.LocationManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.AlarmClock;
import android.telephony.SmsManager;
import android.view.KeyEvent;
import android.media.AudioManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.text.SimpleDateFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/** 工具集：内部 4 级 tier（v0.4 用户侧合并展示为 基础 / 敏感 / Root，基础 = 原只读+普通）。 */
public class Tools {
    public static final int T0 = 0, T1 = 1, T2 = 2, T3 = 3;
    /** 兼容旧字段：用户界面不再展示 T0/T1/T2/T3 字样，请用 levelName。 */
    public static final String[] TIER_NAMES = {"基础", "基础", "敏感", "Root"};

    /** 用户可见三档：0 基础 · 1 敏感 · 2 Root。 */
    public static final int LEVEL_BASIC = 0, LEVEL_SENSITIVE = 1, LEVEL_ROOT = 2;
    public static final String[] LEVEL_NAMES = {"基础", "敏感", "Root"};
    public static final String[] LEVEL_DESC = {
            "只读查询与普通手机操作，直接执行，无需审批。",
            "发短信、直接拨号、删除文件，执行前需审批：人工确认或第二模型自动审核。",
            "CPU 调频、清理内存等 Root 操作，仅工作模式可用，需 Root 已就绪。"
    };

    /** 内部 tier → 用户三档。 */
    public static int levelOfTier(int tier) {
        if (tier <= T1) return LEVEL_BASIC;
        if (tier == T2) return LEVEL_SENSITIVE;
        return LEVEL_ROOT;
    }

    public static int levelOf(Context c, String name) {
        return levelOfTier(tierOf(c, name));
    }

    /** 按内部 tier（0–3）取用户三档名称。 */
    public static String levelName(int tier) {
        if (tier < 0) return "未知";
        if (tier <= T1) return "基础";
        if (tier == T2) return "敏感";
        return "Root";
    }

    /** 按用户三档编号（0–2）取名称。 */
    public static String levelNameOf(int level) {
        if (level <= 0) return "基础";
        if (level == 1) return "敏感";
        return "Root";
    }

    public static String levelDesc(int level) {
        if (level <= 0) return LEVEL_DESC[0];
        if (level == 1) return LEVEL_DESC[1];
        return LEVEL_DESC[2];
    }

    public static class Out {
        public boolean ok;
        public String text;
        public String explain = "";
    }

    private static Out o(boolean ok, String text) {
        Out r = new Out();
        r.ok = ok;
        r.text = text;
        return r;
    }

    // ---------- 档位 ----------
    public static int tierOf(Context c, String name) {
        switch (name) {
            case "get_time": case "get_battery": case "get_device_info": case "weather":
            case "memory_list": case "memory_save": case "memory_delete": case "list_apps":
                return T0;
            case "open_app": case "dial": case "sms_draft": case "flashlight":
            case "set_volume": case "media_control": case "alarm_set":
            case "timer_set": case "open_camera": case "web_search": case "open_url": case "map_search":
            case "ui_observe": case "ui_action": case "http_request": case "file_read": case "open_settings":
                return T1;
            case "sms_send": case "call_direct": case "file_delete": case "file_write":
                return T2;
            case "root_status": case "cpu_info": case "cpu_set": case "cpu_restore":
            case "cpu_restore_all": case "mem_drop":
                return T3;
            default:
                JSONArray arr = Store.myTools(c);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.optJSONObject(i);
                    if (t != null && name.equals(t.optString("name"))) return normalizedMyTier(t);
                }
                return -1;
        }
    }

    public static int normalizedMyTier(JSONObject t) {
        if (t == null) return 1;
        int tr = Math.max(0, Math.min(3, t.optInt("tier", 1)));
        String act = t.optString("action", "");
        if ("root_op".equals(act)) return T3;
        if ("ui_macro".equals(act)) return Math.max(tr, T2);
        if ("http_request".equals(act) && httpSensitive(t)) return Math.max(tr, T2);
        return tr;
    }

    /**
     * 把自造工具的模板参数（{"arg":"..."}）展开成实际将执行的参数，用于审批展示、硬禁止预检与第二模型审核；
     * 执行层仍使用原始 {"arg":...}。展开失败时原样返回，绝不因展示层问题影响执行。
     */
    public static JSONObject approvalArgs(Context c, String name, JSONObject args) {
        JSONObject fallback = args == null ? new JSONObject() : args;
        try {
            JSONArray arr = Store.myTools(c);
            JSONObject t = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && name.equals(o.optString("name", ""))) { t = o; break; }
            }
            if (t == null) return fallback;
            String action = t.optString("action", "");
            String arg = args == null ? "" : args.optString("arg", "");
            JSONObject out = new JSONObject();
            switch (action) {
                case "open_url":
                case "web_get":
                    out.put("url", t.optString("template", "").replace("{arg}", URLEncoder.encode(arg, "UTF-8")));
                    if ("web_get".equals(action)) out.put("method", "GET");
                    else out.put("method", "VIEW");
                    break;
                case "http_request": {
                    out.put("url", t.optString("template", "").replace("{arg}", URLEncoder.encode(arg, "UTF-8")));
                    out.put("method", t.optString("method", "GET"));
                    String hs = t.optString("headers", "");
                    if (!hs.trim().isEmpty()) out.put("headers", hs);
                    String bt = t.optString("body_template", "");
                    if (!bt.isEmpty()) out.put("body", bt.replace("{arg}", arg));
                    out.put("arg", arg);
                    break;
                }
                case "ui_macro":
                    out.put("steps", buildMacroSteps(t.optString("steps", "[]"), arg));
                    out.put("observe", true);
                    out.put("arg", arg);
                    break;
                case "root_op":
                    out.put("root_op", t.optString("root_op", ""));
                    out.put("root_params", t.optString("root_params", "{}"));
                    out.put("arg", arg);
                    break;
                default:
                    return fallback;
            }
            return out;
        } catch (Throwable e) {
            return fallback;
        }
    }

    /** 内置/自造工具名的保留表：自造工具不得覆盖内置工具名。 */
    public static boolean isReservedToolName(String name) {
        if (name == null) return true;
        switch (name) {
            case "get_time": case "get_battery": case "get_device_info": case "weather":
            case "memory_list": case "memory_save": case "memory_delete": case "list_apps":
            case "open_app": case "dial": case "sms_draft": case "flashlight":
            case "set_volume": case "media_control": case "alarm_set": case "timer_set":
            case "open_camera": case "web_search": case "open_url": case "map_search":
            case "ui_observe": case "ui_action": case "http_request": case "file_read": case "file_write":
            case "open_settings": case "sms_send": case "call_direct": case "file_delete":
            case "root_status": case "cpu_info": case "cpu_set": case "cpu_restore":
            case "cpu_restore_all": case "mem_drop": case "tool_create": case "my_tools":
                return true;
            default:
                return false;
        }
    }

    private static final java.util.regex.Pattern P_AUTH_HEADER = java.util.regex.Pattern.compile(
            "(?i)(authorization|proxy[_-]?authorization|cookie|set[_-]?cookie|x[-_]?api[-_]?key|api[_-]?key|x[-_]?auth[-_]?token)");

    /** 判断 HTTP 请求是否属于“写操作/携带鉴权”——任一命中即按敏感档（T2）审批。 */
    private static boolean httpSensitive(JSONObject a) {
        if (a == null) return false;
        String method = a.optString("method", "GET").trim().toUpperCase(Locale.ROOT);
        if (!("GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method))) return true;
        Object h = a.opt("headers");
        if (h != null && h != JSONObject.NULL) {
            String hs = String.valueOf(h);
            if (P_AUTH_HEADER.matcher(hs).find()) return true;
        }
        String body = a.optString("body", "");
        if (body != null && !body.isEmpty()) return true;
        String tpl = a.optString("body_template", "");
        if (!tpl.isEmpty()) return true;
        String url = a.optString("url", "") + " " + a.optString("template", "");
        if (java.util.regex.Pattern.compile("(?i)[?&](api[_-]?key|access[_-]?token|auth[_-]?token|token|password|secret)=[^&\\s]{6,}").matcher(url).find()) return true;
        return false;
    }

    private static boolean riskyUiAction(String act) {
        String s = act == null ? "" : act.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return false;
        switch (s) {
            case "back": case "返回": case "home": case "桌面": case "recents": case "多任务":
            case "wait": case "scroll":
                return false;
            default:
                // click/tap/input/clear_text/long_press/swipe 以及未知动作都按敏感处理
                return true;
        }
    }

    /**
     * 动态风险定级：通用原语按实际参数升级档位，避免用“基础档 ui_action/http_request”绕过三档权限与自动审核。
     *  - ui_action 的点击/输入/滑动等改写动作、ui_macro、非只读/带鉴权头的 HTTP 请求 => T2；
     *  - root_op => T3；其余保持工具自身档位。
     */
    public static int effectiveTier(Context c, String name, JSONObject args) {
        int base = tierOf(c, name);
        if (base < 0) return base;
        if (RootOps.isRestoreOp(name)) return base;
        if ("ui_action".equals(name) && args != null) {
            boolean hasSteps = false;
            JSONArray steps = null;
            Object so = args.opt("steps");
            if (so instanceof JSONArray) steps = (JSONArray) so;
            else if (so != null && so != JSONObject.NULL) {
                try {
                    String raw = String.valueOf(so).trim();
                    if (raw.startsWith("[")) steps = new JSONArray(raw);
                } catch (Exception ignored) {}
            }
            if (steps != null && steps.length() > 0) {
                hasSteps = true;
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject st = steps.optJSONObject(i);
                    if (st != null && riskyUiAction(st.optString("action", ""))) return Math.max(base, T2);
                }
            }
            if (!hasSteps && riskyUiAction(args.optString("action", ""))) return Math.max(base, T2);
        } else if ("http_request".equals(name) && httpSensitive(args)) {
            return Math.max(base, T2);
        } else if (base != T1 || !isReservedToolName(name)) {
            // 自造工具在 tierOf 中已按动作归一化（ui_macro/http_request/root_op）
        }
        return base;
    }

    public static boolean isRootOpName(String name) {
        return tierOf(null, name) == T3;
    }

    /** 该工具在当前模式下是否属于需要审批的敏感操作（工作模式 + 敏感档及以上 + 内部 T2）。 */
    public static boolean needsConfirm(Context c, String mode, String name) {
        return "work".equals(mode) && Store.permLevel(c) >= Store.PERM_SENSITIVE && tierOf(c, name) == T2;
    }

    /** 按当前权限档位（基础/敏感/Root）过滤可用工具；聊天模式始终只允许基础工具。 */
    public static boolean allowed(Context c, String mode, String name, boolean rootTierOn) {
        int t = tierOf(c, name);
        if (t < 0) return false;
        // 恢复类操作是安全回退通道：任何模式、任何权限档位都允许调用（只还原已记录的旧参数）
        if (RootOps.isRestoreOp(name)) return true;
        if ("chat".equals(mode)) return t <= T1;
        int lvl = Store.permLevel(c);
        if (t <= T1) return true;
        if (t == T2) return lvl >= Store.PERM_SENSITIVE;
        return t == T3 && lvl >= Store.PERM_ROOT;
    }

    /** 取内置工具的中文说明（供自动审核上下文使用），未知工具返回空串。 */
    public static String describe(String name) {
        try {
            JSONObject t = oneTool(name, "", 0, name.startsWith("root_") || name.equals("cpu_") || name.equals("mem_drop"));
            if (t == null) return "";
            JSONObject f = t.optJSONObject("function");
            return f == null ? "" : f.optString("description", "");
        } catch (Exception e) {
            return "";
        }
    }

    // ---------- 工具声明 ----------
    private static JSONObject fn(String name, String desc, String props, String[] req) {
        try {
            JSONObject f = new JSONObject();
            f.put("name", name);
            f.put("description", desc);
            JSONObject params = new JSONObject();
            params.put("type", "object");
            params.put("properties", new JSONObject(props));
            JSONArray r = new JSONArray();
            if (req != null) for (String x : req) r.put(x);
            params.put("required", r);
            f.put("parameters", params);
            JSONObject w = new JSONObject();
            w.put("type", "function");
            w.put("function", f);
            return w;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static String p(String type, String desc) {
        try {
            JSONObject o = new JSONObject();
            o.put("type", type);
            o.put("description", desc);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    private static JSONObject oneTool(String name, String desc, int tier, boolean isRoot) {
        if (isRoot) {
            return fn(name, desc, "{\"cluster\":{\"type\":\"string\",\"description\":\"all/little/mid/big，默认 all\"},"
                    + "\"governor\":{\"type\":\"string\",\"description\":\"walt/schedutil/performance/conservative/powersave\"},"
                    + "\"max_mhz\":{\"type\":\"integer\",\"description\":\"CPU 上限 MHz\"},"
                    + "\"min_mhz\":{\"type\":\"integer\",\"description\":\"CPU 下限 MHz\"},"
                    + "\"record_id\":{\"type\":\"string\",\"description\":\"改动记录 id，如 c1a2b3\"}}", new String[0]);
        }
        switch (name) {
            case "get_time":
                return fn("get_time", "获取当前日期、星期和时间", "{}", new String[0]);
            case "get_battery":
                return fn("get_battery", "获取手机电量与是否在充电", "{}", new String[0]);
            case "get_device_info":
                return fn("get_device_info", "获取手机型号、系统版本、存储与运行内存概况", "{}", new String[0]);
            case "weather":
                return fn("weather", "查询某个城市今天的实时天气和最高/最低气温",
                        "{\"city\":" + p("string", "中文城市名，不填默认用户所在城市（绥化）") + "}", new String[0]);
            case "memory_list":
                return fn("memory_list", "查看长期记忆里记着的事", "{}", new String[0]);
            case "memory_save":
                return fn("memory_save", "把关于用户的长期事实存入长期记忆（偏好、重要信息、约定等，简短一句）",
                        "{\"fact\":" + p("string", "要记住的事实，一句简短中文") + "}", new String[]{"fact"});
            case "memory_delete":
                return fn("memory_delete", "按编号删除一条长期记忆（先用 memory_list 查编号）",
                        "{\"index\":" + p("integer", "记忆编号，从 1 开始") + "}", new String[]{"index"});
            case "open_app":
                return fn("open_app", "根据应用名称或包名打开手机上的一个应用；不确定装没装可先调用 list_apps 查看",
                        "{\"name\":" + p("string", "应用名称或包名，例如 微信 / com.tencent.mm") + "}", new String[]{"name"});
            case "list_apps":
                return fn("list_apps", "列出手机上可以打开的桌面应用名称（用于回答「能打开哪些应用」或确认应用是否存在）", "{}", new String[0]);
            case "dial":
                return fn("dial", "打开拨号盘并填好号码（不会直接拨出）",
                        "{\"number\":" + p("string", "电话号码") + "}", new String[]{"number"});
            case "sms_draft":
                return fn("sms_draft", "打开发短信界面并填好收件人和内容（不会直接发出）",
                        "{\"number\":" + p("string", "收件人号码，可空") + ",\"text\":" + p("string", "短信内容") + "}",
                        new String[]{"text"});
            case "flashlight":
                return fn("flashlight", "打开或关闭手电筒",
                        "{\"on\":" + p("boolean", "true 打开，false 关闭") + "}", new String[]{"on"});
            case "set_volume":
                return fn("set_volume", "设置手机某一类音量（媒体/铃声/闹钟/通知），也可静音",
                        "{\"stream\":" + p("string", "media/ring/alarm/notification，默认 media")
                                + ",\"percent\":" + p("integer", "0-100 音量百分比，-1 表示静音") + "}", new String[]{"percent"});
            case "media_control":
                return fn("media_control", "控制正在播放的音乐：pause 暂停 / play 播放 / next 下一首 / prev 上一首",
                        "{\"action\":" + p("string", "play/pause/next/prev") + "}", new String[]{"action"});
            case "alarm_set":
                return fn("alarm_set", "在手机上设置一个闹钟",
                        "{\"hour\":" + p("integer", "小时 0-23") + ",\"minute\":" + p("integer", "分钟 0-59")
                                + ",\"label\":" + p("string", "闹钟备注，可空") + "}", new String[]{"hour", "minute"});
            case "timer_set":
                return fn("timer_set", "在手机上设置一个倒计时（例如煮面 5 分钟、提醒 30 秒）",
                        "{\"seconds\":" + p("integer", "倒计时秒数，1-86400") + ",\"label\":" + p("string", "计时器备注，可空") + "}",
                        new String[]{"seconds"});
            case "open_camera":
                return fn("open_camera", "打开相机", "{}", new String[0]);
            case "web_search":
                return fn("web_search", "用浏览器搜索一个关键词或问题",
                        "{\"query\":" + p("string", "搜索关键词") + "}", new String[]{"query"});
            case "open_url":
                return fn("open_url", "用浏览器打开一个 http/https 网址",
                        "{\"url\":" + p("string", "完整网址，以 http:// 或 https:// 开头") + "}", new String[]{"url"});
            case "map_search":
                return fn("map_search", "在地图里搜索地点或查看路线（例如「绥化火车站」「万达广场」）",
                        "{\"query\":" + p("string", "地点名称或搜索词") + "}", new String[]{"query"});
            case "ui_observe":
                return fn("ui_observe", "观察当前手机屏幕：返回当前应用包名和可读/可点/可输入元素列表（带序号、文字、状态与中心坐标）。用于操作任何 App 前先看清界面。需要用户已开启 486 无障碍服务。",
                        "{\"max_nodes\":" + p("integer", "最多返回元素数，默认 90，最大 160") + "}", new String[0]);
            case "ui_action":
                return fn("ui_action", "在当前手机屏幕上执行通用操作（无障碍）：click 点击 / long_press 长按 / input 输入文字 / clear_text 清空输入框 / scroll 滚动 / tap 坐标点击 / swipe 坐标滑动 / back 返回 / home 回桌面 / recents 最近任务 / wait 等待。"
                                + "动态档位：back/home/recents/scroll/wait 属于基础权限；click/tap/input/clear_text/long_press/swipe 以及未知动作属于敏感操作（工作模式需敏感档并走审批，聊天模式会被拒）。"
                                + "target 可填 ui_observe 返回的序号或文字/描述关键词；支持 steps 批量步骤数组一次执行多步（每项含 action/target/text/direction/x/y/ms），"
                                + "默认执行完自动附最新界面快照（observe=false 可关闭）。任何 App 都能用这套原语操作，不需要提前造专用工具。",
                        "{\"action\":" + p("string", "click/long_press/input/clear_text/scroll/tap/swipe/back/home/recents/wait")
                                + ",\"target\":" + p("string", "界面元素序号（如 12 或 [12]）或文字/描述关键词，可空")
                                + ",\"text\":" + p("string", "input 要输入的文字")
                                + ",\"direction\":" + p("string", "scroll 方向：down/up/left/right，默认 down")
                                + ",\"x\":" + p("number", "tap/swipe 起点 x（屏幕像素）")
                                + ",\"y\":" + p("number", "tap/swipe 起点 y（屏幕像素）")
                                + ",\"x2\":" + p("number", "swipe 终点 x")
                                + ",\"y2\":" + p("number", "swipe 终点 y")
                                + ",\"ms\":" + p("integer", "wait 毫秒或手势时长，默认 300")
                                + ",\"steps\":" + p("string", "可选：JSON 数组字符串，批量步骤，例如 [{\"action\":\"click\",\"target\":\"搜索\"},{\"action\":\"input\",\"text\":\"蓝牙\"}]，最多 12 步")
                                + ",\"observe\":" + p("boolean", "执行完是否返回最新界面快照，默认 true")
                                + ",\"max_nodes\":" + p("integer", "附带快照最多元素数，默认 70") + "}", new String[0]);
            case "http_request":
                return fn("http_request", "通用 HTTP 请求原语：直接请求任意公开 HTTP/HTTPS 接口或网页（GET/POST/PUT/PATCH/DELETE/HEAD/OPTIONS），返回状态、Content-Type 与最多 6000 字正文（HTML 会自动转可读文本）。用于访问任意公开 API、抓取网页，不需要为每个服务造工具。"
                                + "动态档位：GET/HEAD/OPTIONS 且不带鉴权头、不带请求体时属于基础权限（聊天模式可用）；POST/PUT/PATCH/DELETE、带 Authorization/Cookie/API-Key 等鉴权头、带请求体或 URL 查询含凭据时属于敏感操作（需工作模式敏感档并审批）。禁止访问本机/局域网地址，明文 HTTP 禁止携带凭据。",
                        "{\"url\":" + p("string", "完整网址，http:// 或 https:// 开头") + ",\"method\":" + p("string", "HTTP 方法，默认 GET")
                                + ",\"headers\":" + p("string", "可选请求头 JSON 对象字符串，如 {\"Authorization\":\"Bearer ...\"}")
                                + ",\"body\":" + p("string", "POST/PUT/PATCH 请求体字符串，可空")
                                + ",\"format\":" + p("string", "text=自动把 HTML 转可读文本（默认）；raw=保留原始响应")
                                + ",\"timeout_sec\":" + p("integer", "超时秒数 3-45，默认 15")
                                + ",\"max_chars\":" + p("integer", "最多返回正文字数，默认 6000") + "}", new String[]{"url"});
            case "file_read":
                return fn("file_read", "读取公共存储（/storage/emulated/0/）的通用文件工具：list 列目录 / read 读文本文件 / info 看文件信息 / find 按文件名递归搜索（最多 4 层）。需要用户已授予所有文件访问权限。",
                        "{\"action\":" + p("string", "list/read/info/find，默认 list") + ",\"path\":" + p("string", "路径，可写相对路径如 Download/a.txt，或 /sdcard/Download；空=公共存储根目录")
                                + ",\"query\":" + p("string", "find 时的文件名关键词")
                                + ",\"max_chars\":" + p("integer", "read 最多读取字符数，默认 4000，最大 16000") + "}", new String[]{"action"});
            case "file_write":
                return fn("file_write", "【敏感】修改公共存储里的文件：write 覆盖写入文本 / append 追加文本 / mkdir 建目录 / delete 删除文件或目录 / move 移动 / copy 复制文件。工作模式需审批，禁止系统目录与 Android/data、Android/obb 等保护目录。",
                        "{\"action\":" + p("string", "write/append/mkdir/delete/move/copy") + ",\"path\":" + p("string", "源路径，相对（如 Download/a.txt）或 /sdcard/...")
                                + ",\"content\":" + p("string", "write/append 时写入的文本内容，最大 256KB")
                                + ",\"to\":" + p("string", "move/copy 的目标路径")
                                + ",\"recursive\":" + p("boolean", "delete 非空目录时是否递归删除，默认 false") + "}", new String[]{"action", "path"});
            case "open_settings":
                return fn("open_settings", "打开系统设置里的指定面板：wifi/bluetooth/display/sound/battery/storage/location/accessibility/apps/notifications/security/about/date/language/airplane/hotspot，默认总设置页",
                        "{\"panel\":" + p("string", "面板名，如 wifi / display / accessibility / about") + "}", new String[0]);
            case "sms_send":
                return fn("sms_send", "【敏感】直接发送一条短信（工作模式会先向用户确认）",
                        "{\"number\":" + p("string", "收件人号码") + ",\"text\":" + p("string", "短信内容") + "}",
                        new String[]{"number", "text"});
            case "call_direct":
                return fn("call_direct", "【敏感】直接拨出电话（工作模式会先向用户确认）",
                        "{\"number\":" + p("string", "电话号码") + "}", new String[]{"number"});
            case "file_delete":
                return fn("file_delete", "【敏感】删除共享存储里的一个文件（工作模式会先向用户确认，禁止系统目录）",
                        "{\"path\":" + p("string", "文件绝对路径，必须在 /storage/emulated/0/ 下") + "}", new String[]{"path"});
            case "root_status":
                return fn("root_status", "【Root】查看临时 Root 是否在线以及系统负载", "{}", new String[0]);
            case "cpu_info":
                return fn("cpu_info", "【Root】读取三簇 CPU 的当前频率范围与调速器", "{}", new String[0]);
            case "cpu_set":
                return fn("cpu_set", "【Root】修改 CPU 频率上下限和/或调速器（会自动记录原值，可一键恢复）",
                        "{\"cluster\":" + p("string", "all/little/mid/big，默认 all")
                                + ",\"governor\":" + p("string", "walt/schedutil/performance/conservative/powersave")
                                + ",\"max_mhz\":" + p("integer", "上限 MHz，如大核最大 2995")
                                + ",\"min_mhz\":" + p("integer", "下限 MHz") + "}", new String[0]);
            case "cpu_restore":
                return fn("cpu_restore", "【Root】按改动记录 id 把 CPU 频率/调速器恢复成改之前的原值",
                        "{\"record_id\":" + p("string", "改动记录 id，如 c1a2b3") + "}", new String[]{"record_id"});
            case "cpu_restore_all":
                return fn("cpu_restore_all", "【Root】把所有未恢复的 Root 改动全部恢复成原值", "{}", new String[0]);
            case "mem_drop":
                return fn("mem_drop", "【Root】清理系统缓存（drop_caches）", "{}", new String[0]);
            default:
                return null;
        }
    }

    public static JSONArray specs(Context c, String mode, boolean rootTierOn) {
        JSONArray arr = new JSONArray();
        String[] order = {"get_time", "get_battery", "get_device_info", "weather", "open_app", "list_apps", "dial", "sms_draft",
                "flashlight", "set_volume", "media_control", "alarm_set", "timer_set", "open_camera", "web_search",
                "open_url", "map_search", "ui_observe", "ui_action", "http_request", "file_read", "file_write", "open_settings",
                "sms_send", "call_direct", "file_delete",
                "root_status", "cpu_info", "cpu_set", "cpu_restore", "cpu_restore_all", "mem_drop"};
        for (String n : order) {
            if (!allowed(c, mode, n, rootTierOn)) continue;
            JSONObject t = oneTool(n, "", 0, n.startsWith("root_") || n.equals("cpu_") || n.equals("mem_drop"));
            if (t != null && t.length() > 0) arr.put(t);
        }
        if ("chat".equals(mode)) {
            arr.put(fn("memory_list", "查看长期记忆里记着的事", "{}", new String[0]));
            arr.put(fn("memory_save", "把关于用户的长期事实存入长期记忆（偏好、重要信息、约定等，简短一句）",
                    "{\"fact\":" + p("string", "要记住的事实，一句简短中文") + "}", new String[]{"fact"}));
            arr.put(fn("memory_delete", "按编号删除一条长期记忆（先用 memory_list 查编号）",
                    "{\"index\":" + p("integer", "记忆编号，从 1 开始") + "}", new String[]{"index"}));
        }
        // 自造工具
        JSONArray my = Store.myTools(c);
        for (int i = 0; i < my.length(); i++) {
            JSONObject t = my.optJSONObject(i);
            if (t == null) continue;
            String name = t.optString("name");
            int tier = normalizedMyTier(t);
            if (!allowed(c, mode, name, rootTierOn)) continue;
            String desc = "[我的工具·" + levelName(tier) + "] " + t.optString("desc");
            arr.put(fn(name, desc, "{\"arg\":" + p("string", "可选参数，按工具说明填写") + "}", new String[0]));
        }
        // 自造工具工厂
        arr.put(fn("tool_create", "把常用固定流程保存成可复用的「我的工具」（仅复用才需要造工具；一次性任务直接用 ui_observe/ui_action/http_request/file_read 等通用原语即可，不必先造工具）。"
                        + "收录前会请用户确认一次。action 支持：open_url（打开网址，模板用 {arg} 占位）；"
                        + "web_get（GET 网址读文本，模板用 {arg} 占位）；"
                        + "http_request（固定 method/headers/body 模板的 HTTP 请求，模板用 {arg} 占位；非只读或带鉴权头时固定为敏感档）；"
                        + "ui_macro（固定步骤序列的屏幕操作宏，steps 是步骤 JSON 数组字符串，元素同 ui_action 步骤，文本/目标可用 {arg} 占位；含点击/输入/滑动等写操作，固定为敏感档）；"
                        + "root_op（固定 Root 操作，params 固定 JSON，仅当 tier=3）。",
                "{\"name\":" + p("string", "工具英文名，小写字母数字下划线，如 open_bilibili")
                        + ",\"desc\":" + p("string", "中文说明，一句话说清这个工具干什么、arg 是什么")
                        + ",\"tier\":" + p("integer", "0 或 1=基础（直接执行，仅 open_url/web_get/只读 http_request 可用）；2=敏感（需审批；ui_macro 与非只读 http_request 会被强制提升到敏感）；3=Root（仅 action=root_op）")
                        + ",\"action\":" + p("string", "open_url / web_get / http_request / ui_macro / root_op")
                        + ",\"template\":" + p("string", "网址模板（open_url/web_get/http_request 用，{arg} 为参数占位）")
                        + ",\"method\":" + p("string", "http_request 的 HTTP 方法，默认 GET")
                        + ",\"headers\":" + p("string", "http_request 的请求头 JSON 字符串，可空")
                        + ",\"body_template\":" + p("string", "http_request 的请求体模板，可空，可用 {arg} 占位")
                        + ",\"steps\":" + p("string", "ui_macro 的步骤 JSON 数组字符串，例如 [{\"action\":\"click\",\"target\":\"搜索\"},{\"action\":\"input\",\"text\":\"{arg}\"}]")
                        + ",\"root_op\":" + p("string", "action=root_op 时的 op 名，如 cpu_set")
                        + ",\"root_params\":" + p("string", "action=root_op 时的固定参数 JSON 字符串，可空") + "}",
                new String[]{"name", "desc", "tier", "action"}));
        return arr;
    }

    // ---------- 执行 ----------
    private static int streamType(String s) {
        switch (s == null ? "" : s) {
            case "ring": return AudioManager.STREAM_RING;
            case "alarm": return AudioManager.STREAM_ALARM;
            case "notification": return AudioManager.STREAM_NOTIFICATION;
            default: return AudioManager.STREAM_MUSIC;
        }
    }

    public static Out exec(Context c, String name, JSONObject a) {
        if (a == null) a = new JSONObject();
        try {
            switch (name) {
                case "get_time": {
                    SimpleDateFormat f = new SimpleDateFormat("yyyy年M月d日 EEEE HH:mm", Locale.CHINA);
                    return o(true, f.format(new Date()));
                }
                case "get_battery": {
                    BatteryManager bm = (BatteryManager) c.getSystemService(Context.BATTERY_SERVICE);
                    int p = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    boolean chg = bm.isCharging();
                    return o(true, "电量 " + p + "%，" + (chg ? "正在充电" : "未充电"));
                }
                case "get_device_info": {
                    StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
                    long freeGb = (long) ((double) sf.getAvailableBytes() / 1073741824.0 * 10) / 10;
                    long totalGb = (long) ((double) sf.getTotalBytes() / 1073741824.0 * 10) / 10;
                    ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
                    ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    long availMb = mi.availMem / 1048576;
                    return o(true, Build.MANUFACTURER + " " + Build.MODEL + "，Android " + Build.VERSION.RELEASE
                            + "，存储可用 " + freeGb + "GB / " + totalGb + "GB，内存可用 " + availMb + "MB");
                }
                case "weather":
                    return weather(c, a.optString("city", ""));
                case "memory_list": {
                    List<String> m = Store.memory(c);
                    if (m.isEmpty()) return o(true, "长期记忆为空");
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < m.size(); i++) sb.append(i + 1).append(". ").append(m.get(i)).append("\n");
                    return o(true, sb.toString().trim());
                }
                case "memory_save": {
                    String fact = a.optString("fact", "").trim();
                    if (fact.isEmpty()) return o(false, "fact 为空");
                    Store.addMemory(c, fact);
                    return o(true, "已记住：" + fact);
                }
                case "memory_delete": {
                    int idx = a.optInt("index", 0) - 1;
                    List<String> m = Store.memory(c);
                    if (idx < 0 || idx >= m.size()) return o(false, "没有编号 " + (idx + 1) + " 的记忆");
                    String old = m.get(idx);
                    Store.removeMemory(c, idx);
                    return o(true, "已删除记忆：" + old);
                }
                case "open_app":
                    return openApp(c, a.optString("name", "").trim());
                case "list_apps":
                    return listApps(c);
                case "dial": {
                    String num = a.optString("number", "").trim();
                    if (num.isEmpty()) return o(false, "号码为空");
                    Intent i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(num)));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    return o(true, "已打开拨号盘并填入 " + num);
                }
                case "sms_draft": {
                    String num = a.optString("number", "").trim();
                    String text = a.optString("text", "");
                    Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(num)));
                    i.putExtra("sms_body", text);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    return o(true, "已打开发短信界面" + (num.isEmpty() ? "" : "，收件人 " + num));
                }
                case "flashlight": {
                    boolean on = a.optBoolean("on", true);
                    CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
                    String[] ids = cm.getCameraIdList();
                    String id = null;
                    for (String s : ids) {
                        Boolean fl = cm.getCameraCharacteristics(s).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
                        if (fl != null && fl) { id = s; break; }
                    }
                    if (id == null) return o(false, "没有找到闪光灯");
                    cm.setTorchMode(id, on);
                    Store.prefs(c).edit().putBoolean("torch_on", on).apply();
                    return o(true, on ? "手电筒已打开" : "手电筒已关闭");
                }
                case "set_volume": {
                    AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                    int st = streamType(a.optString("stream", "media"));
                    int pct = a.optInt("percent", -1);
                    int max = am.getStreamMaxVolume(st);
                    int idx;
                    if (pct < 0) idx = 0;
                    else idx = Math.round(max * Math.max(0, Math.min(100, pct)) / 100f);
                    am.setStreamVolume(st, idx, 0);
                    return o(true, "音量已设为 " + (pct < 0 ? "静音" : Math.round(idx * 100f / max) + "%"));
                }
                case "media_control": {
                    AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                    String act = a.optString("action", "play");
                    int code;
                    switch (act) {
                        case "play": code = KeyEvent.KEYCODE_MEDIA_PLAY; break;
                        case "pause": code = KeyEvent.KEYCODE_MEDIA_PAUSE; break;
                        case "next": code = KeyEvent.KEYCODE_MEDIA_NEXT; break;
                        case "prev": code = KeyEvent.KEYCODE_MEDIA_PREVIOUS; break;
                        default: return o(false, "不支持的媒体操作：" + act + "（可用 play/pause/next/prev）");
                    }
                    am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
                    am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
                    return o(true, "已发送媒体控制：" + act);
                }
                case "alarm_set": {
                    int h = Math.max(0, Math.min(23, a.optInt("hour", 7)));
                    int m = Math.max(0, Math.min(59, a.optInt("minute", 0)));
                    Intent i = new Intent(AlarmClock.ACTION_SET_ALARM);
                    i.putExtra(AlarmClock.EXTRA_HOUR, h);
                    i.putExtra(AlarmClock.EXTRA_MINUTES, m);
                    i.putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", "486 闹钟"));
                    i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    return o(true, String.format(Locale.CHINA, "已设置闹钟 %02d:%02d", h, m));
                }
                case "timer_set": {
                    int sec = Math.max(1, Math.min(86400, a.optInt("seconds", 60)));
                    Intent i = new Intent(AlarmClock.ACTION_SET_TIMER);
                    i.putExtra(AlarmClock.EXTRA_LENGTH, sec);
                    i.putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", "486 计时器"));
                    i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    String desc = sec >= 3600 ? (sec / 3600 + " 小时 " + (sec % 3600) / 60 + " 分钟")
                            : (sec >= 60 ? (sec / 60 + " 分钟" + (sec % 60 == 0 ? "" : " " + sec % 60 + " 秒")) : (sec + " 秒"));
                    return o(true, "已设置倒计时 " + desc);
                }
                case "open_camera": {
                    Intent i = new Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    return o(true, "已打开相机");
                }
                case "web_search": {
                    String q = a.optString("query", "").trim();
                    if (q.isEmpty()) return o(false, "搜索关键词为空");
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.baidu.com/s?wd=" + Uri.encode(q)));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    return o(true, "已搜索：" + q);
                }
                case "open_url": {
                    String u = a.optString("url", "").trim();
                    if (!u.startsWith("http://") && !u.startsWith("https://")) return o(false, "网址必须以 http:// 或 https:// 开头");
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    return o(true, "已打开网址：" + u);
                }
                case "map_search": {
                    String q = a.optString("query", "").trim();
                    if (q.isEmpty()) return o(false, "地点为空");
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(q)));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    return o(true, "已在地图中搜索：" + q);
                }
                case "sms_send": {
                    String num = a.optString("number", "").trim();
                    String text = a.optString("text", "");
                    if (num.isEmpty()) return o(false, "号码为空");
                    int chk = c.checkSelfPermission("android.permission.SEND_SMS");
                    if (chk != PackageManager.PERMISSION_GRANTED) return o(false, "未授予发送短信权限，请在 486 权限页开启");
                    SmsManager sm = c.getSystemService(SmsManager.class);
                    sm.sendTextMessage(num, null, text, null, null);
                    return o(true, "短信已发送给 " + num);
                }
                case "call_direct": {
                    String num = a.optString("number", "").trim();
                    if (num.isEmpty()) return o(false, "号码为空");
                    int chk = c.checkSelfPermission("android.permission.CALL_PHONE");
                    if (chk != PackageManager.PERMISSION_GRANTED) return o(false, "未授予拨打电话权限，请在 486 权限页开启");
                    Intent i = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(num)));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    return o(true, "正在拨号 " + num);
                }
                case "ui_observe": {
                    if (!UiAccessService.ready()) return o(false, "无障碍服务未开启：请到 486「设置 → 权限与审核 → 系统权限 → 屏幕操作（无障碍）」开启「486 屏幕操作」。");
                    return o(true, UiOps.observe(a.optInt("max_nodes", 90)));
                }
                case "ui_action":
                    return UiOps.run(c, a);
                case "http_request":
                    return NetOps.request(c, a);
                case "file_read":
                    return FileOps.read(c, a);
                case "file_write":
                    return FileOps.write(c, a);
                case "open_settings":
                    return openSettings(c, a.optString("panel", ""));
                case "file_delete": {
                    String path = a.optString("path", "").trim();
                    String base = "/storage/emulated/0/";
                    if (!path.startsWith(base) || path.contains("..") || path.length() <= base.length())
                        return o(false, "路径被拒绝：只允许删除 /storage/emulated/0/ 下的普通文件");
                    File f = new File(path);
                    if (!f.exists()) return o(false, "文件不存在");
                    if (f.isDirectory()) return o(false, "拒绝删除目录，只允许删除单个文件");
                    boolean ok = f.delete();
                    return o(ok, ok ? "已删除 " + path : "删除失败（无权限）");
                }
                case "root_status": case "cpu_info": case "cpu_set": case "cpu_restore":
                case "cpu_restore_all": case "mem_drop": {
                    RootOps.Result r = RootOps.exec(c, name, a);
                    Out out = o(r.ok, r.text);
                    out.explain = r.explain;
                    return out;
                }
                case "tool_create":
                    return o(false, "tool_create 需要在确认流程里处理");
                default:
                    return execMine(c, name, a);
            }
        } catch (Throwable t) {
            return o(false, "执行出错：" + t.getClass().getSimpleName() + " " + (t.getMessage() == null ? "" : t.getMessage()));
        }
    }

    private static Out execMine(Context c, String name, JSONObject a) {
        JSONArray arr = Store.myTools(c);
        JSONObject tool = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject t = arr.optJSONObject(i);
            if (t != null && name.equals(t.optString("name"))) tool = t;
        }
        if (tool == null) return o(false, "没有这个工具：" + name);
        String action = tool.optString("action");
        String tpl = tool.optString("template", "");
        String arg = a.optString("arg", "");
        try {
            switch (action) {
                case "open_url": {
                    String url = tpl.replace("{arg}", URLEncoder.encode(arg, "UTF-8"));
                    if (!url.startsWith("http://") && !url.startsWith("https://")) return o(false, "网址无效");
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                    return o(true, "已打开：" + url);
                }
                case "web_get": {
                    String url = tpl.replace("{arg}", URLEncoder.encode(arg, "UTF-8"));
                    if (!url.toLowerCase(Locale.ROOT).startsWith("http://") && !url.toLowerCase(Locale.ROOT).startsWith("https://")) return o(false, "网址无效");
                    JSONObject q = new JSONObject();
                    q.put("url", url);
                    q.put("method", "GET");
                    q.put("max_chars", 1800);
                    return NetOps.request(c, q);
                }
                case "http_request": {
                    String url = tpl.replace("{arg}", URLEncoder.encode(arg, "UTF-8"));
                    JSONObject ha = new JSONObject();
                    ha.put("url", url);
                    ha.put("method", tool.optString("method", "GET"));
                    if (!tool.optString("headers", "").isEmpty()) ha.put("headers", tool.optString("headers", ""));
                    String bt = tool.optString("body_template", "");
                    if (!bt.isEmpty()) ha.put("body", bt.replace("{arg}", arg));
                    return NetOps.request(c, ha);
                }
                case "ui_macro": {
                    String stepsTpl = tool.optString("steps", "[]");
                    String stepsFilled = buildMacroSteps(stepsTpl, arg);
                    JSONObject ua = new JSONObject();
                    ua.put("steps", stepsFilled);
                    ua.put("observe", true);
                    return UiOps.run(c, ua);
                }
                case "root_op": {
                    JSONObject params = new JSONObject(tool.optString("root_params", "{}"));
                    RootOps.Result r = RootOps.exec(c, tool.optString("root_op"), params);
                    Out out = o(r.ok, r.text);
                    out.explain = r.explain;
                    return out;
                }
                default:
                    return o(false, "未知的自造工具动作：" + action);
            }
        } catch (Throwable t) {
            return o(false, "执行出错：" + t);
        }
    }

    private static Object fillMacroArg(Object v, String arg) throws Exception {
        if (v instanceof String) return ((String) v).replace("{arg}", arg == null ? "" : arg);
        if (v instanceof JSONObject) {
            JSONObject src = (JSONObject) v;
            JSONObject out = new JSONObject();
            Iterator<String> it = src.keys();
            while (it.hasNext()) {
                String k = it.next();
                out.put(k, fillMacroArg(src.opt(k), arg));
            }
            return out;
        }
        if (v instanceof JSONArray) {
            JSONArray src = (JSONArray) v;
            JSONArray out = new JSONArray();
            for (int i = 0; i < src.length(); i++) out.put(fillMacroArg(src.opt(i), arg));
            return out;
        }
        return v;
    }

    /** 解析并填充 ui_macro 的步骤 JSON：用 JSON 结构替换占位，保证引号/换行/反斜杠都被正确转义。 */
    static String buildMacroSteps(String template, String arg) throws Exception {
        JSONArray arr = new JSONArray(template == null || template.trim().isEmpty() ? "[]" : template);
        return ((JSONArray) fillMacroArg(arr, arg)).toString();
    }

    private static Out openSettings(Context c, String panel) {
        String p = panel == null ? "" : panel.trim().toLowerCase(Locale.ROOT);
        String action;
        String label;
        switch (p) {
            case "wifi": action = android.provider.Settings.ACTION_WIFI_SETTINGS; label = "WLAN"; break;
            case "bluetooth": action = android.provider.Settings.ACTION_BLUETOOTH_SETTINGS; label = "蓝牙"; break;
            case "display": case "screen": action = android.provider.Settings.ACTION_DISPLAY_SETTINGS; label = "显示"; break;
            case "sound": action = android.provider.Settings.ACTION_SOUND_SETTINGS; label = "声音与振动"; break;
            case "battery": action = "android.settings.BATTERY_SAVER_SETTINGS"; label = "电池"; break;
            case "storage": action = android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS; label = "存储"; break;
            case "location": action = android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS; label = "位置信息"; break;
            case "accessibility": action = android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS; label = "无障碍"; break;
            case "apps": action = android.provider.Settings.ACTION_APPLICATION_SETTINGS; label = "应用管理"; break;
            case "notifications": action = "android.settings.NOTIFICATION_SETTINGS"; label = "通知"; break;
            case "security": action = android.provider.Settings.ACTION_SECURITY_SETTINGS; label = "安全"; break;
            case "about": action = android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS; label = "关于手机"; break;
            case "date": action = android.provider.Settings.ACTION_DATE_SETTINGS; label = "日期与时间"; break;
            case "language": action = android.provider.Settings.ACTION_LOCALE_SETTINGS; label = "语言"; break;
            case "airplane": action = android.provider.Settings.ACTION_AIRPLANE_MODE_SETTINGS; label = "飞行模式"; break;
            case "hotspot": case "wireless": action = android.provider.Settings.ACTION_WIRELESS_SETTINGS; label = "网络与热点"; break;
            default: action = android.provider.Settings.ACTION_SETTINGS; label = "系统设置"; break;
        }
        try {
            Intent i = new Intent(action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return o(true, "已打开系统设置：" + label);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return o(true, "已打开系统设置总页（该机型没有独立的「" + label + "」面板）");
            } catch (Throwable t2) {
                return o(false, "打开系统设置失败：" + t2.getMessage());
            }
        }
    }

    private static Out listApps(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<android.content.pm.ResolveInfo> ris = pm.queryIntentActivities(main, 0);
            java.util.TreeSet<String> names = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (android.content.pm.ResolveInfo ri : ris) {
                try {
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.equals(c.getPackageName())) continue;
                    // 排除设置里只用于内部跳转的组件；只取有桌面入口的应用
                    String label = String.valueOf(ri.loadLabel(pm)).trim();
                    if (!label.isEmpty()) names.add(label);
                } catch (Throwable ignored) {
                }
            }
            if (names.isEmpty()) return o(false, "没有查询到可打开的应用（包可见性受限）");
            StringBuilder sb = new StringBuilder();
            sb.append("可打开的应用（").append(names.size()).append(" 个）：");
            int i = 0;
            for (String s : names) {
                if (i > 0) sb.append("、");
                sb.append(s);
                if (++i >= 80) { sb.append(" 等"); break; }
            }
            return o(true, sb.toString());
        } catch (Throwable t) {
            return o(false, "读取应用列表失败：" + t.getMessage());
        }
    }

    private static Out openApp(Context c, String q) {
        if (q == null) return o(false, "应用名为空");
        q = q.trim();
        if (q.isEmpty()) return o(false, "应用名为空");
        PackageManager pm = c.getPackageManager();
        Intent launch = null;
        String openedLabel = q;
        String raw = q.replace(" ", "").trim();
        if (raw.startsWith("打开")) raw = raw.substring(2).trim();
        if (raw.startsWith("启动")) raw = raw.substring(2).trim();
        String low = raw.toLowerCase(java.util.Locale.ROOT);
        // 常见别名 → 包名（即便系统语言/应用名不同也能定位）
        String alias = null;
        if (raw.contains("微信")) alias = "com.tencent.mm";
        else if (low.equals("qq") || raw.equals("扣扣")) alias = "com.tencent.mobileqq";
        else if (raw.contains("支付宝") || low.equals("alipay")) alias = "com.eg.android.AlipayGphone";
        else if (raw.contains("淘宝")) alias = "com.taobao.taobao";
        else if (raw.contains("抖音")) alias = "com.ss.android.ugc.aweme";
        else if (raw.contains("哔哩") || low.equals("bilibili")) alias = "tv.danmaku.bili";
        else if (raw.contains("小红书")) alias = "com.xingin.xhs";
        else if (raw.contains("网易云")) alias = "com.netease.cloudmusic";
        else if (raw.contains("高德")) alias = "com.autonavi.minimap";
        else if (raw.contains("百度地图")) alias = "com.baidu.BaiduMap";
        else if (raw.contains("微博")) alias = "com.sina.weibo";
        else if (raw.contains("钉钉")) alias = "com.alibaba.android.rimet";
        else if (raw.contains("拼多多")) alias = "com.xunmeng.pinduoduo";
        else if (raw.contains("京东")) alias = "com.jingdong.app.mall";
        else if (raw.contains("美团")) alias = "com.sankuai.meituan";
        else if (low.equals("chrome") || raw.contains("谷歌浏览器")) alias = "com.android.chrome";
        else if (low.equals("telegram")) alias = "org.telegram.messenger";
        // 1) 包名直接解析
        if (raw.contains(".")) launch = pm.getLaunchIntentForPackage(raw);
        if (launch == null && alias != null) launch = pm.getLaunchIntentForPackage(alias);
        if (launch != null) {
            try { openedLabel = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(launch.getComponent().getPackageName(), 0))); } catch (Throwable ignored) {}
        }
        // 2) 按桌面应用名称模糊匹配（manifest 已声明 LAUNCHER queries，Android 11+ 可见）
        if (launch == null) {
            Intent main = new Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<android.content.pm.ResolveInfo> ris = pm.queryIntentActivities(main, 0);
            String best = null;
            String target = raw.isEmpty() ? low : raw;
            for (android.content.pm.ResolveInfo ri : ris) {
                String label = String.valueOf(ri.loadLabel(pm));
                String pkg = ri.activityInfo.packageName;
                if (label.equalsIgnoreCase(target) || pkg.equalsIgnoreCase(target)) { best = pkg; break; }
                if (best == null && (label.contains(target) || pkg.contains(target))) best = pkg;
            }
            if (best != null) {
                launch = pm.getLaunchIntentForPackage(best);
                try { openedLabel = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(best, 0))); } catch (Throwable ignored) {}
            }
        }
        if (launch == null) return o(false, "没找到应用：" + q);
        try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(launch);
            return o(true, "已打开 " + openedLabel);
        } catch (Throwable t) {
            return o(false, "打开失败：" + openedLabel + "（" + t.getMessage() + "）");
        }
    }

    private static Out weather(Context c, String city) {
        if (city == null || city.trim().isEmpty()) city = Store.prefs(c).getString("city", "绥化");
        try {
            String geo = httpGet("https://geocoding-api.open-meteo.com/v1/search?count=1&language=zh&format=json&name="
                    + URLEncoder.encode(city, "UTF-8"), 8000);
            JSONObject g = new JSONObject(geo);
            JSONArray res = g.optJSONArray("results");
            if (res == null || res.length() == 0) return o(false, "没找到城市：" + city);
            JSONObject loc = res.getJSONObject(0);
            double lat = loc.getDouble("latitude"), lon = loc.getDouble("longitude");
            String w = httpGet(String.format(Locale.US, "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f"
                    + "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m"
                    + "&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timezone=Asia%%2FShanghai", lat, lon), 9000);
            JSONObject o = new JSONObject(w);
            JSONObject cur = o.getJSONObject("current");
            JSONObject day = o.getJSONArray("daily").getJSONObject(0);
            int code = cur.optInt("weather_code", 0);
            return o(true, city + "：当前 " + cur.optDouble("temperature_2m") + "℃（体感 " + cur.optDouble("apparent_temperature")
                    + "℃），" + wmo(code) + "，湿度 " + cur.optInt("relative_humidity_2m") + "%，风速 "
                    + cur.optDouble("wind_speed_10m") + " km/h；今日 " + day.optDouble("temperature_2m_min") + "~"
                    + day.optDouble("temperature_2m_max") + "℃");
        } catch (Throwable t) {
            return o(false, "天气查询失败：" + t.getClass().getSimpleName());
        }
    }

    private static String wmo(int code) {
        if (code == 0) return "晴";
        if (code <= 2) return "多云";
        if (code == 3) return "阴";
        if (code == 45 || code == 48) return "雾";
        if (code >= 51 && code <= 57) return "毛毛雨";
        if (code >= 61 && code <= 67) return "雨";
        if (code >= 71 && code <= 77) return "雪";
        if (code >= 80 && code <= 82) return "阵雨";
        if (code == 85 || code == 86) return "阵雪";
        if (code >= 95) return "雷雨";
        return "未知";
    }

    public static String httpGet(String url, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            Chat.trackConn(conn);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) 486");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return "请求失败：HTTP " + code;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) > 0 && sb.length() < 65536) {
                    if (Chat.isCancelRequested()) return "请求失败：用户已取消任务";
                    sb.append(buf, 0, n);
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "请求失败：" + (Chat.isCancelRequested() ? "用户已取消任务" : t.getClass().getSimpleName());
        } finally {
            if (conn != null) {
                Chat.untrackConn(conn);
                conn.disconnect();
            }
        }
    }
}