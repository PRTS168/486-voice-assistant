package org.voice486.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DeepSeek（OpenAI 兼容）流式对话 + 工具调用 + 人设/记忆/摘要压缩/权限确认。
 * 所有回调都在后台线程触发，UI 层自行 post 到主线程。
 */
public class Chat {

    public interface Ui {
        void onDelta(String piece);
        void onTool(String name, String brief);
        void onStep(String text);
        /** T2 敏感操作确认（工作模式）。阻塞直到用户选择。 */
        boolean confirm(String title, String detail);
        /** 自造工具收录确认。阻塞直到用户选择。 */
        boolean confirmCreate(JSONObject tool, String detail);
        void onDone(String fullText, String error);
    }

    public static class Task {
        public volatile boolean cancelled = false;
        volatile Thread thread;
        private final java.util.List<HttpURLConnection> conns =
                java.util.Collections.synchronizedList(new java.util.ArrayList<HttpURLConnection>());

        public void cancel() {
            cancelled = true;
            Thread t = thread;
            if (t != null) {
                try { t.interrupt(); } catch (Throwable ignored) {}
            }
            java.util.List<HttpURLConnection> copy;
            synchronized (conns) {
                copy = new java.util.ArrayList<>(conns);
                conns.clear();
            }
            for (HttpURLConnection c : copy) {
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }

        void addConn(HttpURLConnection c) {
            if (c == null) return;
            if (cancelled) {
                try { c.disconnect(); } catch (Throwable ignored) {}
                return;
            }
            conns.add(c);
            if (cancelled) {
                if (conns.remove(c)) {
                    try { c.disconnect(); } catch (Throwable ignored) {}
                }
            }
        }

        void removeConn(HttpURLConnection c) {
            if (c != null) conns.remove(c);
        }
    }

    /** 当前执行线程关联的任务：NetOps/UiOps/FileOps/Review 通过它感知取消并登记可断开的连接。 */
    private static final ThreadLocal<Task> CURRENT_TASK = new ThreadLocal<>();

    public static boolean isCancelRequested() {
        Task t = CURRENT_TASK.get();
        return (t != null && t.cancelled) || Thread.currentThread().isInterrupted();
    }

    public static void trackConn(HttpURLConnection c) {
        Task t = CURRENT_TASK.get();
        if (t != null) t.addConn(c);
    }

    public static void untrackConn(HttpURLConnection c) {
        Task t = CURRENT_TASK.get();
        if (t != null) t.removeConn(c);
    }

    /** 发送前的配置预检，返回 null 表示可发送。供 UI 在清空输入框前拦截。 */
    public static String configError(Context c) {
        JSONObject prov = Store.activeProvider(c);
        if (Store.isOfficialProvider(prov)) {
            if (prov.optString("apiKey", "").trim().isEmpty())
                return "还没有设置 DeepSeek 官方服务的 API Key，请到「设置 → 模型与 API」填写，或切换自定义服务商。";
        }
        if (prov.optString("model", "").trim().isEmpty())
            return "当前服务商还没有填写模型名称，请到「设置 → 模型与 API」设置。";
        if (Store.chatUrlFor(prov.optString("baseUrl", "")).isEmpty())
            return "当前服务商接口地址为空，请到「设置 → 模型与 API」设置。";
        return null;
    }

    private static class ToolCall {
        String id = "";
        String name = "";
        StringBuilder args = new StringBuilder();
    }

    static final String BASE = "https://api.deepseek.com/chat/completions";

    /** 每个会话正在进行的生成数：用于语音半窗「全屏」交接后，主界面知道何时该刷新静默完成的回答。 */
    private static final ConcurrentHashMap<String, Integer> ACTIVE = new ConcurrentHashMap<>();

    public static boolean isActive(String sessionId) {
        if (sessionId == null) return false;
        Integer n = ACTIVE.get(sessionId);
        return n != null && n > 0;
    }

    // ---------- 人设 / 系统提示 ----------
    private static String sysPrompt(Context c, String mode, String summary, boolean webOn) {
        StringBuilder sb = new StringBuilder();
        sb.append(Store.persona(c).trim()).append("\n\n");
        String webRule = webOn
                ? "DeepSeek 官方服务端联网工具已开启：需要实时信息、新闻、价格、天气、事实核验或用户给了网页链接时，直接借助模型内置的 deepseek_web_search / deepseek_read_url 联网搜索或阅读链接（由模型自动发起，不需要调用函数）；不要用本地 web_search 工具去打开浏览器搜索页，除非用户明确要求打开搜索页面。回答引用来源时给出处。\n"
                : "联网搜索：当前服务商/模型未启用 DeepSeek 官方服务端联网工具（仅 DeepSeek 官方且模型为 deepseek-flash 时可用）。需要读取网页或公开 API 时用 http_request 直接抓取；需要让用户自己看搜索页时才用本地 web_search。\n";
        if ("work".equals(mode)) {
            int pl = Store.permLevel(c);
            String approval = pl == 0 ? "不涉及审批" : (Store.autoReview(c)
                    ? "第二模型自动审核（" + Review.resolveModel(c) + "）"
                    : "人工确认弹窗");
            sb.append("【当前：工作模式】\n")
                    .append("你能调用本机当前权限档位允许的全部工具完成用户交代的任务。规则：\n")
                    .append("1. 执行任务时每一步都先用一句简短中文说明要做什么（会显示给用户），绝不静默操作。\n")
                    .append("2. 权限分三档（基础 / 敏感 / Root），当前权限档位：").append(Tools.levelNameOf(pl))
                    .append("；敏感操作审批方式：").append(approval).append("。\n")
                    .append("   - 基础（原只读+普通合并）：直接执行，无需审批。\n")
                    .append("   - 敏感（按本次调用动态定档）：发短信、直接拨号、写入/删除/移动/复制文件、发送 POST/PUT/PATCH/DELETE 或带鉴权头的网络请求、ui_action 里的点击/输入/长按/滑动等界面写操作、ui_macro 屏幕宏，以及任何标为敏感的自造工具。执行前由系统审批。若工具结果出现 [自动审核-拒绝] / [自动审核-失败关闭] / [自动审核-硬禁止] / [审核-拒绝]，表示操作未执行——不要原样重试，请向用户说明理由或改用更安全的方案（例如工作模式下改用 ui_action 逐步操作、只读 GET 读取信息）。\n")
                    .append("   - Root（CPU 调频、清理内存等）：仅 Root 档且 Root 就绪时可用；使用前先说明目的与影响。修改 CPU 等参数会自动记录原值并返回记录 id，要告诉用户可用该 id 或\"全部恢复\"一键还原。\n")
                    .append("3. 硬禁止（写死在程序里，调用会被拒绝）：改系统分区、删系统文件、刷机/分区写入、改 SELinux、清空数据、卸载系统应用。用户要求时直接说明不能做。\n")
                    .append("4. 复杂任务先给简短步骤计划，再逐步执行，最后汇报结果。不要编造工具结果。\n")
                    .append("5. 恢复类工具 cpu_restore / cpu_restore_all 是安全回退通道，任何权限档位都可用；用户说「恢复/还原/撤销 CPU 改动」时直接调用，不要因为当前不是 Root 档而拒绝。\n")
                    .append("6. 工具调用失败时不要原样反复重试（相同失败超过两次会被系统拦截）；换一种方法最多再试一次，仍失败就如实告诉用户原因。\n")
                    .append("7. ").append(webRule)
                    .append("8. 多模态输入：用户可能发送图片，或发送视频（486 在本地把视频均匀抽成带时间戳的若干帧画面再传给你，没有音轨）；看到视频帧时按时间顺序理解画面，引用时间点用 [mm:ss]。\n")
                    .append("9. 通用能力（优先直接使用，不要为一次性任务提前造工具）：\n")
                    .append("   - 操作任意 App 界面：先 ui_observe 看当前屏幕元素，再用 ui_action 执行 click/long_press/input/clear_text/scroll/tap/swipe/back/home/recents；target 可用元素序号或文字/描述关键词；已知固定流程可在一次 ui_action 里用 steps 批量执行最多 12 步（文本输入与点击都能完成）；每次操作后可看返回的最新界面再决定下一步。不认识的 App 也能用，不需要先造专用工具；需要用户已在系统设置开启 486 无障碍服务。\n")
                    .append("   - 访问任意公开 HTTP/HTTPS 接口或网页（查数据、调 API、抓网页）：直接用 http_request（支持 GET/POST/PUT/PATCH/DELETE、headers、body），不需要为每个网站造工具；禁止访问本机/局域网地址。\n")
                    .append("   - 读写公共存储：file_read（list/read/info/find）、file_write（write/append/mkdir/delete/move/copy，敏感会走审批）；需要所有文件访问权限。\n")
                    .append("   - 打开系统设置面板：open_settings。\n")
                    .append("   - tool_create 只用于把用户常做的固定流程保存成可复用工具（支持 open_url/web_get/http_request/ui_macro/root_op）；能用通用原语直接完成的，不要造工具。\n")
                    .append("【输出排版】用简洁清晰的中文，像工具型助手：先给结论，再分点说明；段落短，适当用 Markdown（加粗关键词、无序/有序列表、小标题、代码块），不要输出一大坨没有分段的文字，也不要用表格堆砌。\n");
        } else {
            sb.append("【当前：聊天模式】\n")
                    .append("日常聊天为主，回答简短自然、直接给答案。你只有基础权限工具（时间、电量、设备信息、天气、列出应用、打开应用、拨号盘、短信草稿、手电筒、音量、媒体控制、闹钟、计时器、相机、浏览器搜索页、打开网址、地图搜索、屏幕观察 ui_observe、界面返回/回桌面/多任务/滚动等低风险 ui_action、只读 GET 的 http_request、文件读取 file_read、打开系统设置面板 open_settings）；聊天模式下 ui_action 的点击/输入/长按/滑动等写操作、ui_macro、非只读或带鉴权头的 http_request 会被拒（属于敏感档），需要时提示用户切到主页「工作」并切到敏感/Root 档。打开应用失败时先用 list_apps 核对已装应用名称，不要凭空猜测手机里没装；恢复类工具 cpu_restore_all 是安全回退通道，用户要求撤销 Root 改动时也可直接调用。\n")
                    .append("通用能力说明：工作模式下操作任何 App 时先 ui_observe 再 ui_action（target 用序号或文字，支持批量 steps），不需要提前造专用工具；联网读取公开数据/网页用 http_request GET；读公共存储文件用 file_read；一次性任务不要造工具，只有常用固定流程才用 tool_create 保存。\n")
                    .append(webRule)
                    .append("多模态输入：用户可能发送图片，或发送视频（486 会在本地把视频均匀抽成带时间戳的若干帧画面再传给你，没有音轨）。看到视频帧时按时间顺序理解画面，引用时间点用 [mm:ss]。\n")
                    .append("工具调用失败时不要原样反复重试；先核对参数，换一种方法最多再试一次，仍失败就说明原因。\n")
                    .append("长期记忆：用户明确让你记住、或透露了长期有用的偏好/事实时，调用 memory_save 记一句；不确定就别记。不能执行敏感或 Root 类操作，用户要这些时提示切到主页「工作」并切换权限档位。\n")
                    .append("【输出排版】自然、简洁、分段清楚；需要分点时用短列表或加粗小标题，不要用大段密集文字；简单问题直接一两句回答，不要过度使用 Markdown 或表格。\n");
        }
        List<String> mem = Store.memory(c);
        if (!mem.isEmpty() && "chat".equals(mode)) {
            sb.append("\n【长期记忆】\n");
            for (String m : mem) sb.append("- ").append(m).append("\n");
        }
        if (summary != null && !summary.trim().isEmpty()) {
            sb.append("\n【更早对话的摘要】\n").append(summary.trim()).append("\n");
        }
        sb.append("\n【环境】现在时间：")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", Locale.CHINA).format(new Date()))
                .append("；用户所在城市：").append(Store.prefs(c).getString("city", "绥化")).append("。");
        return sb.toString();
    }

    // ---------- 主入口 ----------
    public static Task send(Context ctx, String mode, String sessionId, String userText, Ui ui) {
        return send(ctx, mode, sessionId, userText, null, ui);
    }

    /** 带多模态附件（图片 / 视频抽帧）的发送入口。attachments 可为 null。 */
    public static Task send(Context ctx, String mode, String sessionId, String userText, JSONArray attachments, Ui ui) {
        final Context app = ctx.getApplicationContext();
        final Task task = new Task();
        final String sid = sessionId == null ? "" : sessionId;
        final JSONArray atts = copyArray(attachments);
        ACTIVE.merge(sid, 1, (a, b) -> a + b);
        Thread t = new Thread(() -> {
            CURRENT_TASK.set(task);
            try {
                run(app, mode, sid, userText, atts, ui, task);
            } catch (Throwable ex) {
                try {
                    if (!task.cancelled) ui.onDone("", "内部错误：" + ex.getClass().getSimpleName() + " " + String.valueOf(ex.getMessage()));
                } catch (Throwable ignored) {}
            } finally {
                CURRENT_TASK.remove();
                Thread.interrupted(); // 清理取消时留下的中断标志，避免污染线程池复用线程
                ACTIVE.computeIfPresent(sid, (k, v) -> v <= 1 ? null : v - 1);
            }
        }, "chat-" + System.nanoTime());
        task.thread = t;
        t.start();
        return task;
    }

    private static JSONArray copyArray(JSONArray a) {
        if (a == null) return null;
        try {
            return new JSONArray(a.toString());
        } catch (Throwable t) {
            return null;
        }
    }

    private static void run(Context app, String mode, String sessionId, String userText, JSONArray attachments, Ui ui, Task task) {
        JSONObject prov = Store.activeProvider(app);
        String key = prov.optString("apiKey", "").trim();
        String model = prov.optString("model", "").trim();
        if (model.isEmpty()) model = Store.MODEL_FLASH;
        final String endpoint = Store.chatUrlFor(prov.optString("baseUrl", ""));
        final boolean official = Store.isOfficialProvider(prov);
        final JSONObject extraHeaders = Store.parseHeaders(prov.optString("extraHeaders", ""));
        final boolean webOn = official && webToolsSupported(model);

        JSONArray messages = new JSONArray();
        try {
            // 1) 先落库用户消息（即使后面发现缺 Key / 请求失败，用户输入也不会凭空消失）
            Store.appendUserMsg(app, sessionId, userText, attachments);
            JSONArray all = Store.msgs(app, sessionId);
            if (all.length() == 1) {
                String title = userText.replace("\n", " ").trim();
                if (title.isEmpty() && attachments != null && attachments.length() > 0) {
                    title = Media.hasVideo(attachments) ? "视频" : "图片";
                }
                if (title.length() > 14) title = title.substring(0, 14) + "…";
                Store.touchSession(app, sessionId, title.isEmpty() ? "新会话" : title);
            }
            String cfgErr = configError(app);
            if (cfgErr != null) {
                ui.onDone("", cfgErr);
                return;
            }
            if (task.cancelled) {
                Store.appendMsg(app, sessionId, "step", "work".equals(mode) ? "任务已被用户强制终止" : "已停止回复");
                ui.onDone("", null);
                return;
            }
            // 2) 上下文压缩（超过 48 条时把较早部分压缩成摘要）
            all = maybeCompress(app, sessionId, prov);
            // 3) 组装 messages
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content", sysPrompt(app, mode, Store.summary(app, sessionId), webOn));
            messages.put(sys);
            List<JSONObject> plain = new ArrayList<>();
            for (int i = 0; i < all.length(); i++) {
                JSONObject m = all.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "");
                // 已被压缩进摘要的旧消息只保留在界面历史里，不再重复送入模型
                if (m.optBoolean("sum", false)) continue;
                if ("user".equals(role) || "assistant".equals(role)) plain.add(m);
            }
            int start = Math.max(0, plain.size() - 24);
            // 窗口起点对齐到 user 消息，兼容严格要求首条非 system 为 user 的 OpenAI 兼容服务
            while (start < plain.size() && !"user".equals(plain.get(start).optString("role", ""))) start++;
            if (start >= plain.size()) start = Math.max(0, plain.size() - 24);
            int lastUser = -1;
            for (int i = start; i < plain.size(); i++) {
                if ("user".equals(plain.get(i).optString("role", ""))) lastUser = i;
            }
            for (int i = start; i < plain.size(); i++) {
                JSONObject m = plain.get(i);
                String role = m.optString("role");
                JSONObject mm = new JSONObject();
                mm.put("role", role);
                JSONArray atts = m.optJSONArray("attachments");
                if ("user".equals(role) && atts != null && atts.length() > 0) {
                    if (i == lastUser) {
                        // 只给最新一条用户消息带图片块，避免每一轮重复上传昂贵 token
                        mm.put("content", Media.buildContent(app, atts, s(m, "content")));
                    } else {
                        String note = "\n[" + Media.label(atts) + "：画面已在当时发送过，本轮不重复上传]";
                        mm.put("content", capText(s(m, "content") + note, 20000));
                    }
                } else {
                    mm.put("content", capText(s(m, "content"), 20000));
                }
                if ("assistant".equals(role) && official) {
                    JSONArray stc = m.optJSONArray("server_tool_calls");
                    if (stc != null && stc.length() > 0 && webOn) mm.put("server_tool_calls", stc);
                }
                messages.put(mm);
            }
        } catch (Exception e) {
            if (task.cancelled) {
                ui.onDone("", null);
            } else {
                ui.onDone("", "内部错误：" + e.getMessage());
            }
            return;
        }

        StringBuilder finalText = new StringBuilder();
        boolean rootTierOn = "work".equals(mode) && Store.permLevel(app) >= Store.PERM_ROOT;
        Review.Session revSession = new Review.Session();
        String reviewCtx = buildReviewContext(messages);
        java.util.HashMap<String, Integer> failCount = new java.util.HashMap<>();
        JSONArray finalServerToolCalls = null;
        JSONArray finalAnnotations = null;
        try {
            JSONArray fnTools = Tools.specs(app, mode, rootTierOn);
            for (int round = 0; round < 8; round++) {
                if (task.cancelled) break;
                boolean lastRound = round == 7;
                JSONObject body = new JSONObject();
                body.put("model", model);
                body.put("messages", messages);
                body.put("stream", true);
                JSONArray reqTools = new JSONArray();
                if (!lastRound && fnTools.length() > 0) {
                    for (int i = 0; i < fnTools.length(); i++) reqTools.put(fnTools.opt(i));
                }
                if (webOn) {
                    JSONObject ws = new JSONObject();
                    ws.put("type", "deepseek_web_search");
                    reqTools.put(ws);
                    JSONObject ru = new JSONObject();
                    ru.put("type", "deepseek_read_url");
                    reqTools.put(ru);
                }
                if (reqTools.length() > 0) {
                    body.put("tools", reqTools);
                    body.put("tool_choice", "auto");
                }
                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);

                StringBuilder roundText = new StringBuilder();
                TreeMap<Integer, ToolCall> toolCalls = new TreeMap<>();
                JSONArray roundServerToolCalls = null;
                JSONArray roundAnnotations = null;
                boolean cancelledThisRound = false;
                HttpURLConnection conn = null;
                try {
                    if (task.cancelled) break;
                    conn = (HttpURLConnection) new URL(endpoint).openConnection();
                    task.addConn(conn);
                    conn.setConnectTimeout(20000);
                    conn.setReadTimeout(90000);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    if (!key.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + key);
                    conn.setRequestProperty("Accept", "text/event-stream, application/json");
                    applyExtraHeaders(conn, extraHeaders);
                    OutputStream os = conn.getOutputStream();
                    os.write(payload);
                    os.flush();
                    os.close();
                    int code = conn.getResponseCode();
                    if (task.cancelled) { cancelledThisRound = true; }
                    else if (code != 200) {
                        String err = readAll(conn.getErrorStream());
                        String msg = friendlyHttpError(code, err);
                        String partial = finalText.toString().trim();
                        if (!partial.isEmpty()) {
                            Store.appendAssistantMsg(app, sessionId, partial, finalServerToolCalls);
                            Store.touchSession(app, sessionId, null);
                        }
                        ui.onDone(partial, msg);
                        return;
                    } else {
                        String ct = conn.getContentType();
                        String ctl = ct == null ? "" : ct.toLowerCase(Locale.ROOT);
                        boolean nonStream = !ctl.contains("text/event-stream") && ctl.contains("json");
                        if (nonStream) {
                            String raw = readAllLarge(conn.getInputStream());
                            String err = parseNonStreamResponse(raw, roundText, toolCalls);
                            if (err != null && !err.isEmpty()) throw new RuntimeException(err);
                            if (roundText.length() > 0) {
                                finalText.append(roundText);
                                ui.onDelta(roundText.toString());
                            }
                            try {
                                JSONObject resp = new JSONObject(raw);
                                roundServerToolCalls = resp.optJSONArray("server_tool_calls");
                                roundAnnotations = resp.optJSONArray("annotations");
                            } catch (Exception ignored) {}
                        } else {
                            boolean sawDone = false, sawFinish = false;
                            String roundErr = null;
                            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                            String line;
                            while ((line = br.readLine()) != null) {
                                if (task.cancelled) { cancelledThisRound = true; break; }
                                if (line.isEmpty() || line.startsWith(":")) continue;
                                if (!line.startsWith("data:")) continue;
                                String data = line.substring(5).trim();
                                if (data.isEmpty()) continue;
                                if ("[DONE]".equals(data)) { sawDone = true; continue; }
                                JSONObject chunk;
                                try {
                                    chunk = new JSONObject(data);
                                } catch (Exception pe) {
                                    continue;
                                }
                                if (chunk.has("error")) {
                                    JSONObject er = chunk.optJSONObject("error");
                                    roundErr = er != null ? er.optString("message", er.toString()) : String.valueOf(chunk.opt("error"));
                                    break;
                                }
                                JSONArray choices = chunk.optJSONArray("choices");
                                if (choices == null || choices.length() == 0) continue;
                                JSONObject ch = choices.optJSONObject(0);
                                if (ch == null) continue;
                                String fr = s(ch, "finish_reason");
                                if (!fr.isEmpty()) sawFinish = true;
                                JSONObject ste = ch.optJSONObject("server_tool_event");
                                if (ste != null) emitServerToolEvent(ste, ui);
                                JSONObject delta = ch.optJSONObject("delta");
                                if (delta == null) continue;
                                if (delta.has("server_tool_calls")) {
                                    JSONArray a = delta.optJSONArray("server_tool_calls");
                                    if (a != null) roundServerToolCalls = a;
                                }
                                if (delta.has("annotations")) {
                                    JSONArray a = delta.optJSONArray("annotations");
                                    if (a != null && a.length() > 0) roundAnnotations = a;
                                }
                                String piece = s(delta, "content");
                                if (piece != null && !piece.isEmpty()) {
                                    roundText.append(piece);
                                    finalText.append(piece);
                                    ui.onDelta(piece);
                                }
                                JSONArray tcs = delta.optJSONArray("tool_calls");
                                if (tcs != null) {
                                    for (int i = 0; i < tcs.length(); i++) {
                                        JSONObject tc = tcs.optJSONObject(i);
                                        if (tc == null) continue;
                                        int idx = tc.optInt("index", i);
                                        ToolCall call = toolCalls.get(idx);
                                        if (call == null) {
                                            call = new ToolCall();
                                            toolCalls.put(idx, call);
                                        }
                                        String id = s(tc, "id");
                                        if (id != null && !id.isEmpty()) call.id = id;
                                        JSONObject fn = tc.optJSONObject("function");
                                        if (fn != null) {
                                            String nm = s(fn, "name");
                                            if (nm != null && !nm.isEmpty()) call.name = nm;
                                            String ar = s(fn, "arguments");
                                            if (ar != null) call.args.append(ar);
                                        }
                                    }
                                }
                            }
                            br.close();
                            if (!cancelledThisRound && !task.cancelled) {
                                if (roundErr != null) throw new RuntimeException(roundErr);
                                // 流提前断开（既没有 [DONE] 也没有 finish_reason 且没有任何正文/工具调用）不能当成功
                                if (!sawDone && !sawFinish && roundText.length() == 0 && toolCalls.isEmpty())
                                    throw new java.io.IOException("连接提前中断（未收到完整响应或结束标记）");
                            }
                        }
                    }
                } finally {
                    if (conn != null) {
                        task.removeConn(conn);
                        try { conn.disconnect(); } catch (Throwable ignored) {}
                    }
                }
                if (cancelledThisRound || task.cancelled) break;
                if (roundServerToolCalls != null) finalServerToolCalls = roundServerToolCalls;
                if (roundAnnotations != null) finalAnnotations = roundAnnotations;

                if (!toolCalls.isEmpty() && !lastRound) {
                    // 为每个 tool_call 固定唯一且稳定的 id：缺失或重复时在两处（assistant tool_calls / tool 结果）共用同一个 id
                    java.util.HashSet<String> usedIds = new java.util.HashSet<>();
                    int autoSeq = 0;
                    for (ToolCall tc : toolCalls.values()) {
                        if (tc.name == null || tc.name.trim().isEmpty()) tc.name = "";
                        String id = tc.id == null ? "" : tc.id.trim();
                        if (id.isEmpty() || usedIds.contains(id)) {
                            String nid;
                            do { nid = "call_r" + round + "_" + (autoSeq++); } while (usedIds.contains(nid));
                            tc.id = nid;
                            id = nid;
                        } else {
                            tc.id = id;
                        }
                        usedIds.add(id);
                    }
                    JSONArray tcArr = new JSONArray();
                    for (ToolCall tc : toolCalls.values()) {
                        JSONObject o = new JSONObject();
                        o.put("id", tc.id);
                        o.put("type", "function");
                        JSONObject fn = new JSONObject();
                        fn.put("name", tc.name);
                        fn.put("arguments", tc.args.toString());
                        o.put("function", fn);
                        tcArr.put(o);
                    }
                    JSONObject am = new JSONObject();
                    am.put("role", "assistant");
                    if (roundText.length() > 0) am.put("content", roundText.toString());
                    else am.put("content", JSONObject.NULL);
                    am.put("tool_calls", tcArr);
                    if (roundServerToolCalls != null && roundServerToolCalls.length() > 0) {
                        am.put("server_tool_calls", roundServerToolCalls);
                    }
                    messages.put(am);
                    for (ToolCall tc : toolCalls.values()) {
                        if (task.cancelled) break;
                        JSONObject args = new JSONObject();
                        try {
                            if (tc.args.length() > 0) args = new JSONObject(tc.args.toString());
                        } catch (Exception ignored) {
                        }
                        String sig = tc.name + "|" + tc.args;
                        int failed = failCount.getOrDefault(sig, 0);
                        String result;
                        if (failed >= 2) {
                            result = "[防循环] 相同工具调用已失败 2 次，本次已阻止，不要再次重试。请直接向用户说明失败原因，或改用其他方案。";
                        } else {
                            result = handleCall(app, mode, rootTierOn, tc.name, args, ui, sessionId, revSession, reviewCtx, task);
                            if (task.cancelled) break;
                            if (looksLikeToolFailure(result)) failCount.put(sig, failed + 1);
                            else failCount.remove(sig);
                        }
                        JSONObject tm = new JSONObject();
                        tm.put("role", "tool");
                        tm.put("tool_call_id", tc.id);
                        tm.put("content", capText(result == null ? "" : result, 12000));
                        messages.put(tm);
                    }
                    if (task.cancelled) break;
                    continue;
                }
                break; // 没有工具调用 -> 结束
            }
            if (task.cancelled) {
                // 用户中途停止：保留已经生成的半截回答，避免历史里只剩提问没有回答
                String partial = finalText.toString().trim();
                if (!partial.isEmpty()) {
                    Store.appendAssistantMsg(app, sessionId, partial, finalServerToolCalls);
                    Store.touchSession(app, sessionId, null);
                }
                Store.appendMsg(app, sessionId, "step", "work".equals(mode) ? "任务已被用户强制终止" : "已停止回复");
                ui.onDone(partial, null);
                return;
            }
            String finalStr = finalText.toString().trim();
            if (!finalStr.isEmpty()) {
                finalStr = appendSources(finalStr, finalAnnotations);
                Store.appendAssistantMsg(app, sessionId, finalStr, finalServerToolCalls);
                Store.touchSession(app, sessionId, null);
                ui.onDone(finalStr, null);
            } else {
                ui.onDone("", "模型没有返回内容，请重试。");
            }
        } catch (Exception e) {
            if (task.cancelled) {
                String t = finalText.toString().trim();
                if (!t.isEmpty()) {
                    Store.appendAssistantMsg(app, sessionId, t, finalServerToolCalls);
                    Store.touchSession(app, sessionId, null);
                }
                Store.appendMsg(app, sessionId, "step", "work".equals(mode) ? "任务已被用户强制终止" : "已停止回复");
                ui.onDone(t, null);
            } else {
                String partial = finalText.toString().trim();
                if (!partial.isEmpty()) {
                    try {
                        Store.appendAssistantMsg(app, sessionId, partial, finalServerToolCalls);
                        Store.touchSession(app, sessionId, null);
                    } catch (Throwable ignored) {}
                }
                String em = e.getMessage() == null ? "" : e.getMessage();
                if ("连接提前中断（未收到完整响应或结束标记）".equals(em)) {
                    ui.onDone(partial, "连接提前中断，回答可能不完整，请重试。");
                } else {
                    ui.onDone(partial, "网络请求失败：" + e.getClass().getSimpleName() + " " + String.valueOf(em));
                }
            }
        }
    }

    private static String capText(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "\n…（内容过长已截断）";
    }

    /** 解析非流式 JSON 响应（部分 OpenAI 兼容服务即使 stream=true 也只返回普通 JSON）。返回非空字符串表示错误。 */
    private static String parseNonStreamResponse(String raw, StringBuilder roundText, TreeMap<Integer, ToolCall> toolCalls) {
        try {
            JSONObject resp = new JSONObject(raw);
            if (resp.has("error")) {
                JSONObject er = resp.optJSONObject("error");
                return er != null ? er.optString("message", er.toString()) : String.valueOf(resp.opt("error"));
            }
            JSONArray choices = resp.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return null;
            JSONObject ch = choices.optJSONObject(0);
            if (ch == null) return null;
            JSONObject msg = ch.optJSONObject("message");
            if (msg == null) msg = ch.optJSONObject("delta");
            if (msg == null) return null;
            String content = s(msg, "content");
            if (!content.isEmpty()) roundText.append(content);
            JSONArray tcs = msg.optJSONArray("tool_calls");
            if (tcs != null) {
                for (int i = 0; i < tcs.length(); i++) {
                    JSONObject tc = tcs.optJSONObject(i);
                    if (tc == null) continue;
                    ToolCall call = new ToolCall();
                    call.id = s(tc, "id");
                    JSONObject fn = tc.optJSONObject("function");
                    if (fn != null) {
                        call.name = s(fn, "name");
                        call.args.append(s(fn, "arguments"));
                    }
                    toolCalls.put(i, call);
                }
            }
            return null;
        } catch (Exception e) {
            return "响应不是合法 JSON：" + e.getMessage();
        }
    }

    /** DeepSeek 官方联网工具目前要求 deepseek-flash（v4.1 Flash）。 */
    static boolean webToolsSupported(String model) {
        if (model == null || model.trim().isEmpty()) return true;
        String m = model.toLowerCase(Locale.US);
        return m.contains("deepseek-flash") || m.contains("v4.1-flash") || m.contains("v4-flash");
    }

    /** 显示服务端联网工具进度（call_started / call_completed），不涉及本地执行。 */
    private static void emitServerToolEvent(JSONObject ste, Ui ui) {
        try {
            String type = s(ste, "type");
            JSONObject call = ste.optJSONObject("call");
            if (call == null) return;
            String callType = s(call, "type");
            JSONObject action = call.optJSONObject("action");
            String at = action == null ? "" : s(action, "type");
            if (at.isEmpty() && action != null) at = s(action, "action");
            boolean searchTool = callType.contains("web_search") || "search".equals(at) || "open_page".equals(at) || "find_in_page".equals(at);
            String label;
            if ("search".equals(at)) {
                JSONArray qs = action.optJSONArray("queries");
                StringBuilder qb = new StringBuilder();
                if (qs != null) {
                    for (int i = 0; i < qs.length(); i++) {
                        if (i > 0) qb.append(" / ");
                        qb.append(qs.optString(i));
                    }
                }
                label = "联网搜索 · " + brief(qb.toString(), 90);
            } else if ("open_page".equals(at)) {
                label = "打开网页 · " + brief(s(action, "url"), 90);
            } else if ("find_in_page".equals(at)) {
                label = "页内查找 · " + brief(s(action, "pattern"), 50);
            } else if ("read_link".equals(at) || callType.contains("read_url")) {
                label = "阅读链接 · " + brief(s(action, "url"), 90);
            } else {
                String kind = call.optString("kind", "");
                String fallback = brief(callType.isEmpty() ? kind : callType, 40);
                label = fallback.isEmpty() ? "联网检索" : ("联网检索 · " + fallback);
            }
            if ("call_completed".equals(type)) {
                String status = s(call, "status");
                if ("failed".equals(status)) {
                    ui.onStep(label + " · 失败");
                } else if ("search".equals(at) || at.contains("search")) {
                    JSONArray src = call.optJSONArray("sources");
                    int n = src == null ? 0 : src.length();
                    ui.onStep(label + (n > 0 ? " · 已检索 " + n + " 条来源" : " · 完成"));
                } else {
                    ui.onStep(label + " · 完成");
                }
            } else if ("call_started".equals(type)) {
                ui.onStep(label);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把 DeepSeek 返回的 url_citation 去重后附在回答末尾，方便查看出处。 */
    private static String appendSources(String text, JSONArray annotations) {
        if (annotations == null || annotations.length() == 0) return text;
        // 模型正文已经自带来源/链接时不再重复追加
        if (text.contains("http://") || text.contains("https://") || text.contains("来源")) return text;
        try {
            java.util.LinkedHashMap<String, String> src = new java.util.LinkedHashMap<>();
            for (int i = 0; i < annotations.length(); i++) {
                JSONObject o = annotations.optJSONObject(i);
                if (o == null) continue;
                JSONObject uc = o.optJSONObject("url_citation");
                if (uc == null) continue;
                String url = s(uc, "url").trim();
                if (url.isEmpty() || src.containsKey(url)) continue;
                String title = s(uc, "title").trim();
                src.put(url, title.isEmpty() ? url : title);
                if (src.size() >= 6) break;
            }
            if (src.isEmpty()) return text;
            StringBuilder sb = new StringBuilder(text).append("\n\n来源：\n");
            for (java.util.Map.Entry<String, String> e : src.entrySet()) {
                sb.append("- ").append(e.getValue()).append("：").append(e.getKey()).append("\n");
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            return text;
        }
    }

    // ---------- 工具调用处理（权限/审核/执行/审计/步骤） ----------
    private static String handleCall(Context app, String mode, boolean rootTierOn, String name, JSONObject args, Ui ui,
                                     String sessionId, Review.Session rev, String reviewCtx, Task task) {
        if (task != null && task.cancelled) return "任务已取消，操作未执行。";
        // 自造工具把 {"arg":...} 展开成实际请求/宏步骤，仅用于审批展示、硬禁止与第二模型审核；执行层仍传原始 args
        JSONObject approvalArgs = Tools.approvalArgs(app, name, args);
        String argsBrief = Review.safeArgsBrief(approvalArgs, 120);
        // 自造工具
        if ("tool_create".equals(name)) {
            try {
                String nm = args.optString("name", "").trim();
                String desc = args.optString("desc", "").trim();
                int tier = args.optInt("tier", 1);
                String action = args.optString("action", "").trim();
                String tpl = args.optString("template", "");
                if (!nm.matches("^[a-z][a-z0-9_]{1,23}$"))
                    return "工具名不合法：只能小写字母开头，含小写字母/数字/下划线，2-24 位";
                if (Tools.isReservedToolName(nm))
                    return "工具名「" + nm + "」与内置/保留工具重名，请换一个名字。";
                if (desc.isEmpty()) return "工具说明 desc 不能为空，请用一句话说明功能与参数。";
                if (tier < 0 || tier > 3) return "tier 只能是 0/1/2/3（0 或 1=基础，2=敏感，3=Root）";
                if (!"open_url".equals(action) && !"web_get".equals(action) && !"http_request".equals(action)
                        && !"ui_macro".equals(action) && !"root_op".equals(action))
                    return "action 只能是 open_url / web_get / http_request / ui_macro / root_op";
                boolean rootOp = "root_op".equals(action);
                String macroSteps = "";
                String httpMethod = "GET";
                String httpHeaders = "";
                String httpBodyTpl = "";
                String rootParams = "{}";
                if (rootOp) {
                    String rop = args.optString("root_op", "");
                    if (!RootOps.isRootOp(rop)) return "root_op 不在 Root 能力包白名单里";
                    rootParams = args.optString("root_params", "{}").trim();
                    if (rootParams.isEmpty()) rootParams = "{}";
                    try { new JSONObject(rootParams); } catch (Exception e) {
                        return "root_params 必须是合法的 JSON 对象字符串，例如 {\"governor\":\"performance\"}";
                    }
                    if (tier != 3) tier = 3;
                } else if ("ui_macro".equals(action)) {
                    if (tier == 3) return "ui_macro 不能设为 3 档，只有 root_op 类工具才能设为 3 档";
                    macroSteps = args.optString("steps", "").trim();
                    if (!macroSteps.startsWith("[")) return "ui_macro 需要 steps 步骤 JSON 数组字符串，例如 [{\"action\":\"click\",\"target\":\"搜索\"},{\"action\":\"input\",\"text\":\"{arg}\"}]";
                    try {
                        JSONArray sa = new JSONArray(macroSteps);
                        if (sa.length() == 0 || sa.length() > 12) return "ui_macro steps 需要 1-12 步";
                        for (int i = 0; i < sa.length(); i++) {
                            JSONObject st = sa.optJSONObject(i);
                            if (st == null || st.optString("action", "").trim().isEmpty()) return "ui_macro 第 " + (i + 1) + " 步缺少 action";
                        }
                        // 用含引号/换行/反斜杠的样本验证填充后仍是合法 JSON
                        Tools.buildMacroSteps(macroSteps, "486\"\\\n测试");
                    } catch (Exception e) {
                        return "ui_macro steps 不是合法 JSON 数组：" + e.getClass().getSimpleName();
                    }
                    tier = Math.max(tier, 2);
                } else {
                    if (tier == 3) return "只有 root_op 类工具才能设为 3 档";
                    String test = tpl.replace("{arg}", "1");
                    if (!test.startsWith("http://") && !test.startsWith("https://"))
                        return "template 必须是 http(s) 网址模板";
                    if ("http_request".equals(action)) {
                        httpMethod = args.optString("method", "GET").trim().toUpperCase(java.util.Locale.ROOT);
                        if (!httpMethod.matches("GET|POST|PUT|PATCH|DELETE|HEAD")) httpMethod = "GET";
                        httpHeaders = args.optString("headers", "").trim();
                        if (!httpHeaders.isEmpty()) {
                            try { new JSONObject(httpHeaders); } catch (Exception e) { return "headers 必须是 JSON 对象字符串"; }
                        }
                        httpBodyTpl = args.optString("body_template", "");
                    }
                }
                if (tier == 3 && "chat".equals(mode)) {
                    // 允许在聊天会话里造，但必须用户确认收录；执行时聊天会话不可用
                }
                JSONObject tool = new JSONObject();
                tool.put("name", nm);
                tool.put("desc", desc);
                tool.put("tier", tier);
                tool.put("action", action);
                if (rootOp) {
                    tool.put("root_op", args.optString("root_op", ""));
                    tool.put("root_params", rootParams);
                } else if ("ui_macro".equals(action)) {
                    tool.put("steps", macroSteps);
                } else {
                    tool.put("template", tpl);
                    if ("http_request".equals(action)) {
                        tool.put("method", httpMethod);
                        tool.put("headers", httpHeaders);
                        tool.put("body_template", httpBodyTpl);
                    }
                }
                // 固定风险归一化：ui_macro 不低于敏感，非只读/带鉴权头的 http_request 不低于敏感，root_op 为 Root
                int normalizedTier = Tools.normalizedMyTier(tool);
                if (normalizedTier != tier) {
                    tier = normalizedTier;
                    tool.put("tier", tier);
                }
                String detail = "名字：" + nm + "\n档位：" + Tools.levelName(tier) + "\n功能：" + desc
                        + (rootOp ? ("\nRoot 操作：" + s(args, "root_op") + " " + rootParams)
                        : ("ui_macro".equals(action) ? ("\n屏幕步骤：" + macroSteps) : ("\n网址模板：" + tpl)));
                if (task != null && task.cancelled) return "任务已取消，未收录工具。";
                boolean ok = ui.confirmCreate(tool, detail);
                if (task != null && task.cancelled) return "任务已取消，未收录工具。";
                if (ok) {
                    Store.addMyTool(app, tool);
                    Store.audit(app, "tool", "收录自造工具 " + nm + " (" + Tools.levelName(tier) + ")");
                    ui.onTool("tool_create", "已收录「" + nm + "」到我的工具");
                    ui.onStep("已收录自造工具「" + nm + "」→ 我的工具");
                    return "已收录到「我的工具」库，现在可以直接调用它了。";
                }
                return "用户拒绝收录这个工具。";
            } catch (Throwable t) {
                return "造工具失败：" + t.getClass().getSimpleName();
            }
        }

        int tier = Tools.effectiveTier(app, name, args);
        if (tier < 0) return "没有这个工具：" + name;
        int toolLevel = Tools.levelOfTier(tier);
        int permLevel = "work".equals(mode) ? Store.permLevel(app) : Store.PERM_BASIC;
        if (task != null && task.cancelled) return "任务已取消，操作未执行。";
        // 恢复类操作：安全回退通道，不受聊天/基础档限制；任何档位下都能一键还原 Root 改动
        if (RootOps.isRestoreOp(name)) {
            if (!Root.rootOk()) {
                Store.audit(app, "deny", name + " 拒绝：Root 不在线");
                ui.onTool(name, "已拒绝（Root 不在线）");
                return "Root 不在线（重启后需重新激活临时 Root）；也可以稍后在设置页「一键恢复 Root 改动」重试，记录不会丢。";
            }
            Tools.Out out = Tools.exec(app, name, args);
            ui.onTool(name, out.ok ? "已恢复" : "恢复失败");
            ui.onStep("恢复 Root 改动：" + Review.redact(brief(out.text, 100)));
            Store.audit(app, "root", "assistant " + name + " " + argsBrief + " → " + Review.redact(brief(out.text, 100)));
            return out.text;
        }
        // 权限判定（v0.4 三档：基础 / 敏感 / Root；按本次调用参数动态定档）
        if ("chat".equals(mode) && toolLevel > Tools.LEVEL_BASIC) {
            String r = "聊天模式只能使用基础权限工具（低风险读取、打开链接/应用、返回桌面等），不能执行「" + Tools.levelName(tier) + "」档工具或动作 " + name
                    + (tier == Tools.T2 ? "（如点击/输入/滑动、ui_macro、非只读/带鉴权的 http_request 属于敏感操作）" : "")
                    + "，请切到工作模式并切换权限档位。";
            Store.audit(app, "deny", "chat 拒绝 " + name + " " + argsBrief);
            ui.onTool(name, "已拒绝（聊天模式仅基础权限）");
            return r;
        }
        if (toolLevel == Tools.LEVEL_SENSITIVE && permLevel < Store.PERM_SENSITIVE) {
            Store.audit(app, "deny", name + " 拒绝：当前为基础权限 " + argsBrief);
            ui.onTool(name, "已拒绝（当前基础权限）");
            return "已拒绝：本次调用需要敏感权限（点击/输入/滑动、ui_macro、非只读或带鉴权的网络请求等都算敏感操作），当前是基础权限。请在主页把权限切到「敏感」或「Root」。";
        }
        if (toolLevel == Tools.LEVEL_ROOT) {
            if (!"work".equals(mode) || permLevel < Store.PERM_ROOT || !rootTierOn) {
                Store.audit(app, "deny", name + " 拒绝：Root 档位未开启");
                ui.onTool(name, "已拒绝（Root 档位未开启）");
                return "已拒绝：Root 档位未开启（请在主页把权限切到 Root）。";
            }
            if (!Root.rootOk()) {
                Store.audit(app, "deny", name + " 拒绝：Root 不在线");
                ui.onTool(name, "已拒绝（Root 不在线）");
                return "Root 不在线（重启后需在 PC 上重新激活临时 Root），本次无法执行。";
            }
        }
        // 敏感操作审批（内部 T2）：确定性硬禁止永远先于人工确认与第二模型
        if ("work".equals(mode) && tier == Tools.T2) {
            if (task != null && task.cancelled) return "任务已取消，操作未执行。";
            String hard = Review.hardDeny(app, name, approvalArgs);
            if (hard != null) {
                Review.Verdict hv = new Review.Verdict();
                hv.decision = Review.D_HARD;
                hv.risk = "high";
                hv.reason = hard;
                hv.model = "";
                try { Review.log(app, mode, name, approvalArgs, hv.decision, hv.risk, hv.reason, "", 0); } catch (Throwable ignored) {}
                Store.audit(app, "deny", "硬禁止 " + name + " " + argsBrief);
                ui.onTool(name, "已硬禁止");
                ui.onStep("硬禁止 · " + name + " · " + hard);
                return "[自动审核-硬禁止] " + hard + "。操作未执行，不要重试；请向用户说明原因。";
            }
            if (Store.autoReview(app)) {
                if (rev == null) rev = new Review.Session();
                // 1) 预算 / 熔断 → 转人工确认
                if (rev.exhausted()) {
                    String why = rev.exhaustedReason();
                    ui.onStep("自动审核 → 转人工 · " + why);
                    if (task != null && task.cancelled) return "任务已取消，操作未执行。";
                    String detail = "工具：" + name + "\n参数：" + argsBrief + "\n\n" + why + "，已转人工确认。";
                    boolean ok = ui.confirm("敏感操作确认", detail);
                    if (task != null && task.cancelled) return "任务已取消，操作未执行。";
                    Review.log(app, mode, name, approvalArgs, ok ? "human_allow" : "human_deny", "delegated", why, "human", 0);
                    if (!ok) {
                        Store.audit(app, "deny", "用户拒绝敏感 " + name + " " + argsBrief);
                        ui.onTool(name, "用户已取消");
                        return "用户取消了该敏感操作。";
                    }
                } else {
                    // 2) 第二模型只读审查
                    rev.noteCall();
                    String rmodel = Review.resolveModel(app);
                    ui.onStep("自动审核 · " + rmodel + " 审查 " + name + " …");
                    Review.Verdict v = Review.review(app, mode, name, approvalArgs, reviewCtx, rev);
                    if (task != null && task.cancelled) {
                        ui.onTool(name, "已取消");
                        return "任务已取消，操作未执行。";
                    }
                    if (v.allow()) {
                        rev.noteAllow();
                        ui.onStep("自动审核通过 · 风险 " + v.risk + " · " + v.reason + " · " + v.ms + "ms");
                    } else if (Review.D_FALLBACK.equals(v.decision)) {
                        rev.noteDeny(true);
                        ui.onTool(name, "自动审核失败关闭");
                        ui.onStep("自动审核失败关闭 · " + v.reason);
                        return "[自动审核-失败关闭] " + v.reason + "。操作未执行，不要重试；请向用户说明原因或改用更安全的方案。";
                    } else {
                        rev.noteDeny(false);
                        ui.onTool(name, "自动审核拒绝");
                        ui.onStep("自动审核拒绝 · 风险 " + v.risk + " · " + v.reason);
                        return "[自动审核-拒绝] 审核模型否决了本次操作，理由：" + v.reason
                                + "。操作未执行，不要原样重试；请向用户说明原因或改用更安全的方案。";
                    }
                }
            } else {
                // 人工确认
                if (task != null && task.cancelled) return "任务已取消，操作未执行。";
                String detail = "工具：" + name + "\n参数：" + argsBrief + "\n\n这是敏感操作，确认后 486 将立即执行。";
                boolean ok = ui.confirm("敏感操作确认", detail);
                if (task != null && task.cancelled) return "任务已取消，操作未执行。";
                Review.log(app, mode, name, approvalArgs, ok ? "human_allow" : "human_deny", "human", "人工确认", "human", 0);
                if (!ok) {
                    Store.audit(app, "deny", "用户拒绝敏感 " + name + " " + argsBrief);
                    ui.onTool(name, "用户已取消");
                    return "用户取消了该敏感操作。";
                }
            }
        }
        if (task != null && task.cancelled) return "任务已取消，操作未执行。";
        // 执行
        Tools.Out out = Tools.exec(app, name, args);
        String res = out.text == null ? "" : out.text;
        Store.audit(app, tier == Tools.T3 ? "root" : "tool", name + " " + argsBrief + " → " + Review.redact(brief(res, 160)));
        String stepLine;
        if (tier == Tools.T3 && out.explain != null && !out.explain.isEmpty()) {
            stepLine = name + "：" + Review.redact(brief(out.explain, 140)) + (out.ok ? "" : "（未完全成功）");
        } else {
            stepLine = name + "(" + argsBrief + ")：" + Review.redact(brief(res, 140));
        }
        stepLine = Review.redact(stepLine);
        ui.onTool(name, Review.redact(brief(res, 80)));
        ui.onStep(stepLine);
        if ("work".equals(mode)) {
            try {
                JSONObject st = new JSONObject();
                st.put("role", "step");
                st.put("content", stepLine);
                st.put("t", System.currentTimeMillis());
                JSONArray arr = Store.msgs(app, sessionId);
                arr.put(st);
                Store.saveMsgs(app, sessionId, arr);
            } catch (Exception ignored) {
            }
        }
        return res;
    }

    static String s(JSONObject o, String k) { Object v = o == null ? null : o.opt(k); return (v == null || v == JSONObject.NULL) ? "" : String.valueOf(v); }

    /** 判断工具返回是否属于失败/被拒，用于重复失败防循环（不把正常业务结果误判成失败）。 */
    private static boolean looksLikeToolFailure(String r) {
        if (r == null || r.isEmpty()) return true;
        return r.startsWith("已拒绝") || r.startsWith("[自动审核") || r.startsWith("[审核")
                || r.startsWith("用户取消") || r.startsWith("用户拒绝") || r.startsWith("任务已取消")
                || r.startsWith("任务已被") || r.startsWith("已取消") || r.startsWith("没有这个工具")
                || r.startsWith("打开失败") || r.startsWith("没找到") || r.startsWith("请求失败")
                || r.startsWith("查询失败") || r.startsWith("失败") || r.startsWith("root_op 不在")
                || r.contains("不在线（重启后") || r.contains("权限，未开启") || r.contains("只能使用基础权限")
                || r.contains("未授予") || r.contains("路径被拒绝") || r.contains("工具名不合法")
                || r.contains("与内置/保留工具重名") || r.contains("root_params 必须是")
                || r.contains("ui_macro") || r.contains("造工具失败") || r.contains("参数") && r.contains("不合法");
    }

    private static String brief(String s, int n) {
        if (s == null) return "";
        s = s.replace("\n", " ").trim();
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    /** 为第二模型审核器准备脱敏后的最近对话上下文（用户请求 + 助手说明）。 */
    private static String buildReviewContext(JSONArray messages) {
        StringBuilder sb = new StringBuilder();
        if (messages == null) return "";
        int from = Math.max(1, messages.length() - 8);
        for (int i = from; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role", "");
            if (!"user".equals(role) && !"assistant".equals(role)) continue;
            String c = msgText(m).trim();
            if (c.isEmpty()) continue;
            sb.append("user".equals(role) ? "用户：" : "助手：").append(brief(Review.redact(c), 220)).append("\n");
        }
        String out = sb.toString().trim();
        if (out.length() > 1200) out = out.substring(out.length() - 1200);
        return out;
    }

    private static String msgText(JSONObject m) {
        if (m == null) return "";
        Object content = m.opt("content");
        if (content instanceof JSONArray) {
            JSONArray arr = (JSONArray) content;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject b = arr.optJSONObject(i);
                if (b != null && "text".equals(b.optString("type"))) {
                    String t = b.optString("text", "");
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append("\n");
                        sb.append(t);
                    }
                }
            }
            return sb.toString();
        }
        return content == null || content == JSONObject.NULL ? "" : String.valueOf(content);
    }

    // ---------- 上下文压缩 ----------
    private static void applyExtraHeaders(HttpURLConnection conn, JSONObject headers) {
        if (conn == null || headers == null) return;
        try {
            java.util.Iterator<String> it = headers.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = headers.optString(k, "");
                if (!k.isEmpty() && !v.isEmpty()) conn.setRequestProperty(k, v);
            }
        } catch (Exception ignored) {
        }
    }

    private static JSONArray maybeCompress(Context app, String sessionId, JSONObject prov) {
        JSONArray all = Store.msgs(app, sessionId);
        if (isCancelRequested()) return all;
        int plainCount = 0;
        for (int i = 0; i < all.length(); i++) {
            JSONObject m = all.optJSONObject(i);
            if (m == null || m.optBoolean("sum", false)) continue;
            String role = m.optString("role");
            if ("user".equals(role) || "assistant".equals(role)) plainCount++;
        }
        // 长程对话：超过 48 条未压缩消息时，把最早的部分并入摘要，但消息本体永久保留（界面历史不丢）
        if (plainCount <= 48) return all;
        try {
            StringBuilder old = new StringBuilder();
            int keepFrom = -1, cnt = 0;
            // 保留最后 20 条未压缩普通消息在模型上下文里
            for (int i = all.length() - 1; i >= 0; i--) {
                JSONObject m = all.optJSONObject(i);
                if (m == null || m.optBoolean("sum", false)) continue;
                String role = m.optString("role");
                if ("user".equals(role) || "assistant".equals(role)) {
                    cnt++;
                    if (cnt >= 20) { keepFrom = i; break; }
                }
            }
            if (keepFrom <= 0) return all;
            for (int i = 0; i < keepFrom; i++) {
                JSONObject m = all.optJSONObject(i);
                if (m == null || m.optBoolean("sum", false)) continue;
                String role = m.optString("role");
                if (!"user".equals(role) && !"assistant".equals(role)) continue;
                old.append("user".equals(role) ? "用户：" : "486：").append(s(m, "content")).append("\n");
            }
            if (old.length() == 0) return all;
            if (isCancelRequested()) return all;
            String prev = Store.summary(app, sessionId);
            String curModel = prov.optString("model", "").trim();
            if (curModel.isEmpty()) curModel = Store.MODEL_FLASH;
            // 摘要属于后台整理任务：官方 DeepSeek 下用便宜的 flash，自定义服务商沿用当前模型
            String sumModel = (Store.isOfficialProvider(prov) && Store.MODEL_PRO.equals(curModel)) ? Store.MODEL_FLASH : curModel;
            String sum = summarize(app, Store.chatUrlFor(prov.optString("baseUrl", "")), Store.parseHeaders(prov.optString("extraHeaders", "")),
                    prov.optString("apiKey", ""), sumModel, prev, old.toString());
            if (isCancelRequested()) return all; // 压缩途中被用户停止：不落任何标记，历史保持原样
            if (sum != null && !sum.isEmpty()) {
                Store.setSummary(app, sessionId, sum);
                // 只打压缩标记，不删除历史消息：界面仍可完整回看长对话
                for (int i = 0; i < keepFrom; i++) {
                    JSONObject m = all.optJSONObject(i);
                    if (m == null || m.optBoolean("sum", false)) continue;
                    String role = m.optString("role");
                    if ("user".equals(role) || "assistant".equals(role)) m.put("sum", true);
                }
                Store.saveMsgs(app, sessionId, all);
                Store.audit(app, "sys", "上下文压缩：旧消息 " + keepFrom + " 条 → 摘要 " + sum.length() + " 字（历史保留）");
                return all;
            }
        } catch (Throwable ignored) {
        }
        return all;
    }

    private static String summarize(Context app, String endpoint, JSONObject extraHeaders, String key, String model, String prev, String oldText) throws Exception {
        if (isCancelRequested() || endpoint == null || endpoint.isEmpty()) return null;
        JSONObject body = new JSONObject();
        body.put("model", model);
        JSONArray msgs = new JSONArray();
        JSONObject sys = new JSONObject();
        sys.put("role", "system");
        sys.put("content", "把「已有摘要」和「新记录」合并成 300 字以内的事实性摘要：保留用户的称呼/偏好/约定/重要事实、已经做过的事、未完成事项和下一步；不要编造，不要用 Markdown，只输出摘要正文。");
        msgs.put(sys);
        JSONObject u = new JSONObject();
        u.put("role", "user");
        u.put("content", (prev == null || prev.isEmpty() ? "" : "【已有摘要】" + prev + "\n") + "【新记录】\n" + oldText);
        msgs.put(u);
        body.put("messages", msgs);
        body.put("stream", false);
        body.put("max_tokens", 500);
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(endpoint).openConnection();
            trackConn(conn);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(45000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            String k = key == null ? "" : key.trim();
            if (!k.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + k);
            applyExtraHeaders(conn, extraHeaders);
            OutputStream os = conn.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            if (isCancelRequested() || code != 200) return null;
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            String l;
            while ((l = br.readLine()) != null) {
                if (isCancelRequested()) { br.close(); return null; }
                sb.append(l);
            }
            br.close();
            if (isCancelRequested()) return null;
            JSONObject r = new JSONObject(sb.toString());
            return s(r.getJSONArray("choices").getJSONObject(0).getJSONObject("message"), "content").trim();
        } finally {
            if (conn != null) {
                untrackConn(conn);
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    // ---------- 工具 ----------
    /** 读取非流式 JSON 响应体（上限 4MB，防止异常服务把内存吃满）。 */
    private static String readAllLarge(java.io.InputStream in) throws java.io.IOException {
        if (in == null) return "";
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n, total = 0;
        while ((n = in.read(buf)) != -1) {
            if (isCancelRequested()) throw new java.io.InterruptedIOException("cancelled");
            total += n;
            if (total > 4 * 1024 * 1024) { bos.write(buf, 0, Math.max(0, n - (total - 4 * 1024 * 1024))); break; }
            bos.write(buf, 0, n);
        }
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String readAll(java.io.InputStream in) {
        if (in == null) return "";
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null && sb.length() < 2000) sb.append(l);
            br.close();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String friendlyHttpError(int code, String body) {
        if (code == 401) return "API Key 无效或已失效（401）。";
        if (code == 402) return "账户余额不足或额度受限（402）。";
        if (code == 429) return "请求太频繁或额度受限（429），稍后再试。";
        String b = body == null ? "" : body;
        if (b.length() > 160) b = b.substring(0, 160);
        return "请求失败 HTTP " + code + (b.isEmpty() ? "" : "：" + b);
    }
}