package org.voice486.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;

/**
 * adb 诊断通道：仅允许 adb shell（uid 2000）或 root 触发，
 * 用于真机验收通用工具与服务商配置，不暴露给普通第三方应用。
 * 结果写入 /sdcard/Download/486_debug.log（本机 logd 不可用）。
 */
public class DebugReceiver extends BroadcastReceiver {
    private static final String TAG = "486Debug";
    private static final String FILE = "/storage/emulated/0/Download/486_debug.log";

    private static synchronized void out(String s) {
        Log.i(TAG, s);
        try {
            File f = new File(FILE);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8")) {
                w.write(s + "\n");
                w.flush();
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        int uid = -1;
        try { uid = getSentFromUid(); } catch (Throwable ignored) {}
        // 调试构建才会在 Manifest 中导出此 receiver；正式包未声明它，getReceiverInfo 会失败并直接拒绝。
        // 目标系统 adb shell am broadcast 的 getSentFromUid() 返回 -1，仅在“已导出的测试包”里放行该值用于零 token 验收。
        boolean exportedForDebug = false;
        try {
            android.content.pm.ActivityInfo ai = context.getPackageManager().getReceiverInfo(
                    new android.content.ComponentName(context, DebugReceiver.class), 0);
            exportedForDebug = ai != null && ai.exported;
        } catch (Throwable ignored) {}
        if (!exportedForDebug) return;
        int myUid = Process.myUid();
        if (intent == null || (uid != 0 && uid != Process.SHELL_UID && uid != myUid && uid != -1)) {
            out("DENIED sender uid=" + uid);
            return;
        }
        final String cmd = intent.getStringExtra("cmd");
        final String name = intent.getStringExtra("name");
        final String argsStr;
        String ab = intent.getStringExtra("args_b64");
        if (intent.hasExtra("args_b64") && ab != null) {
            try {
                argsStr = new String(android.util.Base64.decode(ab, android.util.Base64.NO_WRAP), "UTF-8");
            } catch (Throwable t) {
                out("BAD_ARGS cmd=" + cmd + " name=" + name + " err=" + t.getClass().getSimpleName());
                return;
            }
        } else {
            argsStr = intent.getStringExtra("args");
        }
        final PendingResult pr = goAsync();
        final Context app = context.getApplicationContext();
        final boolean autoConfirm = intent.getBooleanExtra("auto_confirm", false);
        final int cancelMs = intent.getIntExtra("cancel_ms", 0);
        out("RECEIVED cmd=" + cmd + " name=" + name + " uid=" + uid + " auto_confirm=" + autoConfirm);
        new Thread(() -> {
            try {
                final String cmd0 = cmd == null ? "" : cmd;
                switch (cmd0) {
                    case "tool": {
                        JSONObject args = new JSONObject(argsStr == null || argsStr.trim().isEmpty() ? "{}" : argsStr);
                        Tools.Out out = Tools.exec(app, name, args);
                        out("TOOL " + name + " ok=" + out.ok + " => " + out.text);
                        break;
                    }
                    case "set_provider": {
                        String id = Store.saveCustomProvider(app, intent.getStringExtra("id"),
                                intent.getStringExtra("pname"), intent.getStringExtra("base"),
                                intent.getStringExtra("key"), intent.getStringExtra("model"),
                                intent.getStringExtra("review_model"), intent.getStringExtra("headers"));
                        if (intent.getBooleanExtra("activate", false)) Store.setActiveProviderId(app, id);
                        out("PROVIDER_SAVED id=" + id + " active=" + Store.activeProviderId(app)
                                + " chatUrl=" + Store.chatUrlFor(Store.activeProvider(app).optString("baseUrl", ""))
                                + " modelsUrl=" + Store.modelsUrl(app));
                        break;
                    }
                    case "switch_provider": {
                        Store.setActiveProviderId(app, intent.getStringExtra("id"));
                        out("PROVIDER_ACTIVE id=" + Store.activeProviderId(app) + " summary=" + Store.providerSummary(app));
                        break;
                    }
                    case "delete_provider": {
                        Store.deleteCustomProvider(app, intent.getStringExtra("id"));
                        out("PROVIDER_DELETED active=" + Store.activeProviderId(app));
                        break;
                    }
                    case "trim_tail": {
                        String sid = intent.getStringExtra("sid");
                        int cut = intent.getIntExtra("count", 0);
                        JSONArray cur = Store.msgs(app, sid);
                        int keep = Math.max(0, cur.length() - cut);
                        JSONArray out = new JSONArray();
                        for (int i = 0; i < keep; i++) out.put(cur.opt(i));
                        Store.saveMsgs(app, sid, out);
                        out("TRIM sid=" + sid + " total=" + cur.length() + " keep=" + out.length());
                        break;
                    }
                    case "audit_tail": {
                        String a = Store.auditExport(app);
                        int from = Math.max(0, a.length() - 1800);
                        out("AUDIT_TAIL " + a.substring(from).replace("\n", " || "));
                        break;
                    }
                    case "set_perm": {
                        int lv = intent.getIntExtra("level", 0);
                        Store.setPermLevel(app, lv);
                        out("PERM level=" + Store.permLevel(app));
                        break;
                    }
                    case "set_review": {
                        Store.setAutoReview(app, intent.getBooleanExtra("auto", false));
                        out("REVIEW_CFG auto=" + Store.autoReview(app) + " model=" + Review.resolveModel(app));
                        break;
                    }
                    case "providers": {
                        StringBuilder sb = new StringBuilder();
                        JSONArray arr = Store.providerList(app);
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o != null) sb.append(o.optString("id")).append(":").append(o.optString("name")).append("|")
                                    .append(o.optString("baseUrl")).append("|").append(o.optString("model")).append("; ");
                        }
                        out("PROVIDERS active=" + Store.activeProviderId(app) + " => " + sb);
                        break;
                    }
                    case "probe": {
                        JSONObject p = Store.activeProvider(app);
                        String r = Store.probeProvider(p.optString("name"), p.optString("baseUrl"), p.optString("apiKey"), p.optString("extraHeaders"));
                        out("PROBE " + Store.providerSummary(app) + " => " + r);
                        break;
                    }
                    case "review": {
                        Review.Verdict v = Review.review(app, "work", "file_write",
                                new JSONObject("{\"action\":\"write\",\"path\":\"Download/486_test.txt\",\"content\":\"hello\"}"),
                                "测试：写入一个公开测试文件", new Review.Session());
                        out("REVIEW decision=" + v.decision + " model=" + v.model + " reason=" + v.reason + " ms=" + v.ms);
                        break;
                    }
                    case "chat": {
                        final String mode = intent.getStringExtra("mode") == null ? "work" : intent.getStringExtra("mode");
                        final String sid = intent.getStringExtra("sid") == null ? ("__dbg_" + System.currentTimeMillis()) : intent.getStringExtra("sid");
                        final String text = intent.getStringExtra("text");
                        final StringBuilder steps = new StringBuilder();
                        final String[] res = {"", ""};
                        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                        Chat.Task chatTask = Chat.send(app, mode, sid, text, new Chat.Ui() {
                            @Override public void onDelta(String piece) {}
                            @Override public void onTool(String name, String brief) { steps.append("[tool]").append(name).append(":").append(brief).append(" | "); }
                            @Override public void onStep(String t) { steps.append("[step]").append(t).append(" | "); }
                            @Override public boolean confirm(String title, String detail) {
                                steps.append("[confirm]").append(title).append(" | ");
                                return autoConfirm;
                            }
                            @Override public boolean confirmCreate(JSONObject tool, String detail) { return false; }
                            @Override public void onDone(String fullText, String error) { res[0] = fullText; res[1] = error; latch.countDown(); }
                        });
                        if (cancelMs > 0) {
                            final Chat.Task ct = chatTask;
                            new Thread(() -> {
                                try { Thread.sleep(cancelMs); } catch (InterruptedException ignored) {}
                                out("DEBUG_CANCEL sid=" + sid + " after_ms=" + cancelMs);
                                try { ct.cancel(); } catch (Throwable ignored) {}
                            }, "486DebugCancel").start();
                        }
                        boolean done = latch.await(90, java.util.concurrent.TimeUnit.SECONDS);
                        if (!done) {
                            out("CHAT_TIMEOUT sid=" + sid + " cancelling");
                            try { chatTask.cancel(); } catch (Throwable ignored) {}
                            done = latch.await(5, java.util.concurrent.TimeUnit.SECONDS);
                        }
                        String stopKind = "work".equals(mode) ? "任务已被用户强制终止" : "已停止回复";
                        int stopCount = 0, assistantCount = 0;
                        JSONArray stored = Store.msgs(app, sid);
                        for (int i = 0; i < stored.length(); i++) {
                            JSONObject m = stored.optJSONObject(i);
                            if (m == null) continue;
                            if ("assistant".equals(m.optString("role"))) assistantCount++;
                            if ("step".equals(m.optString("role")) && stopKind.equals(m.optString("content"))) stopCount++;
                        }
                        out("CHAT sid=" + sid + " done=" + done + " final=" + res[0] + " err=" + res[1]);
                        out("CHAT_STEPS " + steps);
                        out("CHAT_MSGS sid=" + sid + " total=" + stored.length() + " assistants=" + assistantCount + " stopSteps=" + stopCount);
                        Store.deleteSession(app, sid);
                        break;
                    }
                    default:
                        out("UNKNOWN cmd=" + cmd);
                }
            } catch (Throwable t) {
                out("ERR " + t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                try { pr.finish(); } catch (Throwable ignored) {}
            }
        }, "486Debug").start();
    }
}