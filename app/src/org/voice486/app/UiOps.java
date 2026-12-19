package org.voice486.app;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;

/**
 * 通用屏幕操作原语（无障碍）：ui_observe 读取当前界面元素，ui_action 执行点击/长按/输入/滚动/手势/系统导航。
 * 不针对任何具体 App 写专用脚本，模型可组合这些原语完成未预置工具的长尾任务。
 */
public class UiOps {
    private static final Object LOCK = new Object();
    private static final ArrayList<AccessibilityNodeInfo> CACHE = new ArrayList<>();
    private static String CACHE_PKG = "";
    private static long CACHE_AT = 0;

    private static final String ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE = "ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE";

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

    private static String safeStr(CharSequence cs) {
        if (cs == null) return "";
        return cs.toString().replaceAll("\\s+", " ").trim();
    }

    private static String shortStr(String s, int n) {
        if (s == null) return "";
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    private static String hintText(AccessibilityNodeInfo n) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                return safeStr(n.getHintText());
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    private static boolean interesting(AccessibilityNodeInfo n) {
        if (n == null) return false;
        try {
            if (n.isClickable() || n.isLongClickable() || n.isEditable() || n.isScrollable() || n.isCheckable()) return true;
            if (!safeStr(n.getText()).isEmpty() || !safeStr(n.getContentDescription()).isEmpty()) return true;
            if (!hintText(n).isEmpty()) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void walk(AccessibilityNodeInfo node, int depth, int maxNodes, StringBuilder lines, int[] visited) {
        if (node == null || depth > 45 || visited[0] >= 900) return;
        visited[0]++;
        try {
            if (!node.isVisibleToUser()) return;
        } catch (Throwable ignored) {
        }
        if (interesting(node) && CACHE.size() < maxNodes) {
            try {
                String text = safeStr(node.getText());
                String desc = safeStr(node.getContentDescription());
                String hint = hintText(node);
                if (node.isPassword() && !text.isEmpty()) text = "••••";
                String label = !text.isEmpty() ? text : (!desc.isEmpty() ? desc : "");
                if (label.isEmpty() && !hint.isEmpty()) label = "（空，提示：" + hint + "）";
                else if (!label.isEmpty() && !desc.isEmpty() && !desc.equals(text) && desc.length() <= 24) label += " / " + desc;
                StringBuilder flags = new StringBuilder();
                if (node.isClickable()) flags.append("可点");
                if (node.isEditable()) { if (flags.length() > 0) flags.append("|"); flags.append("可编辑"); }
                if (node.isScrollable()) { if (flags.length() > 0) flags.append("|"); flags.append("可滚"); }
                if (node.isCheckable()) { if (flags.length() > 0) flags.append("|"); flags.append(node.isChecked() ? "已选" : "可勾"); }
                if (node.isLongClickable()) { if (flags.length() > 0) flags.append("|"); flags.append("可长按"); }
                if (node.isFocused()) { if (flags.length() > 0) flags.append("|"); flags.append("焦点"); }
                if (!node.isEnabled()) { if (flags.length() > 0) flags.append("|"); flags.append("禁用"); }
                int idx = CACHE.size();
                CACHE.add(node);
                lines.append("[").append(idx).append("]");
                if (flags.length() > 0) lines.append(" ").append(flags);
                if (!label.isEmpty()) lines.append(" \"").append(shortStr(label, 70)).append("\"");
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0) {
                    lines.append(" (").append(r.centerX()).append(",").append(r.centerY()).append(")");
                }
                lines.append("\n");
            } catch (Throwable ignored) {
            }
        }
        int cnt = 0;
        try {
            cnt = node.getChildCount();
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < cnt; i++) {
            if (CACHE.size() >= maxNodes || visited[0] >= 900) break;
            AccessibilityNodeInfo ch = null;
            try {
                ch = node.getChild(i);
            } catch (Throwable ignored) {
            }
            if (ch != null) walk(ch, depth + 1, maxNodes, lines, visited);
        }
    }

    private static String observeLocked(int maxNodes) {
        UiAccessService svc = UiAccessService.INSTANCE;
        if (svc == null) return "无障碍服务未开启：请在系统设置 → 无障碍 → 已下载的应用里开启「486 屏幕操作」，或到 486 设置页的「系统权限」点击「去开启」。";
        AccessibilityNodeInfo root = svc.rootSafe();
        if (root == null) return "无障碍已开启，但当前没有可读取的窗口（可能在切换界面、锁屏或安全窗口）。请稍后再观察。";
        CACHE.clear();
        String pkg = safeStr(root.getPackageName());
        if (pkg.isEmpty()) pkg = UiAccessService.currentPackageGuess();
        CACHE_PKG = pkg;
        CACHE_AT = System.currentTimeMillis();
        if (maxNodes <= 0) maxNodes = 90;
        if (maxNodes > 160) maxNodes = 160;
        StringBuilder lines = new StringBuilder();
        int[] visited = {0};
        walk(root, 0, maxNodes, lines, visited);
        String body = lines.toString();
        if (body.isEmpty()) body = "（没有可读的文字或控件，可能是游戏/画布界面，可用 tap 坐标或 swipe 手势）\n";
        if (body.length() > 5600) body = body.substring(0, 5600) + "\n…（界面元素过多已截断，可用 max_nodes 调大或滚动查看）\n";
        return "当前界面：" + (pkg.isEmpty() ? "未知应用" : pkg) + " · 可操作元素 " + CACHE.size() + " 个\n" + body
                + "提示：ui_action 的 target 可填 [序号]（如 12）或文字/描述关键词；界面变化后序号会失效，需重新 ui_observe。";
    }

    public static String observe(int maxNodes) {
        synchronized (LOCK) {
            return observeLocked(maxNodes);
        }
    }

    private static boolean matches(String hay, String needleLower) {
        return hay != null && !hay.isEmpty() && hay.toLowerCase(Locale.ROOT).contains(needleLower);
    }

    private static AccessibilityNodeInfo findLive(AccessibilityNodeInfo node, String targetLower, boolean needEditable, int depth, int[] visited) {
        if (node == null || depth > 45 || visited[0] >= 900) return null;
        visited[0]++;
        AccessibilityNodeInfo best = null;
        int bestScore = 0;
        try {
            if (!node.isVisibleToUser()) return null;
            if (!needEditable || node.isEditable()) {
                String t = safeStr(node.getText());
                String d = safeStr(node.getContentDescription());
                String h = hintText(node);
                String id = safeStr(node.getViewIdResourceName());
                int score = 0;
                if (t.equalsIgnoreCase(targetLower)) score += 6;
                else if (matches(t, targetLower)) score += 3;
                if (d.equalsIgnoreCase(targetLower)) score += 5;
                else if (matches(d, targetLower)) score += 2;
                if (!h.isEmpty() && matches(h, targetLower)) score += 2;
                if (!id.isEmpty() && matches(id, targetLower)) score += 1;
                if (score > 0) {
                    if (needEditable && node.isEditable()) score += 6;
                    if (node.isClickable()) score += 1;
                    if (!node.isEnabled()) score -= 2;
                    if (score > bestScore) {
                        best = node;
                        bestScore = score;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (best != null && bestScore >= 8) return best;
        int cnt = 0;
        try {
            cnt = node.getChildCount();
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < cnt; i++) {
            AccessibilityNodeInfo ch = null;
            try {
                ch = node.getChild(i);
            } catch (Throwable ignored) {
            }
            AccessibilityNodeInfo r = findLive(ch, targetLower, needEditable, depth + 1, visited);
            if (r != null) return r;
        }
        return best;
    }

    private static class Res {
        AccessibilityNodeInfo node;
        String err;
    }

    private static AccessibilityNodeInfo focusedEditable(UiAccessService svc) {
        for (int i = 0; i < CACHE.size(); i++) {
            AccessibilityNodeInfo n = CACHE.get(i);
            try {
                if (n.isEditable() && n.isFocused()) return n;
            } catch (Throwable ignored) {
            }
        }
        try {
            AccessibilityNodeInfo root = svc.rootSafe();
            if (root != null) {
                AccessibilityNodeInfo f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (f != null && f.isEditable()) return f;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Res resolveTarget(UiAccessService svc, String target, boolean needEditable) {
        Res r = new Res();
        String t = target == null ? "" : target.trim();
        if (t.isEmpty()) {
            if (needEditable) {
                AccessibilityNodeInfo f = focusedEditable(svc);
                if (f != null) { r.node = f; return r; }
                r.err = "没有找到当前聚焦的输入框，请先 ui_observe 并指定 target（序号或输入框提示文字）。";
                return r;
            }
            r.err = "缺少 target（界面元素序号或文字关键词）。";
            return r;
        }
        String num = t;
        if (num.startsWith("[") && num.endsWith("]")) num = num.substring(1, num.length() - 1);
        if (num.startsWith("#")) num = num.substring(1);
        if (num.matches("\\d{1,3}")) {
            int idx = Integer.parseInt(num);
            if (idx >= 0 && idx < CACHE.size()) {
                AccessibilityNodeInfo n = CACHE.get(idx);
                boolean alive = false;
                try {
                    alive = n.refresh();
                } catch (Throwable ignored) {
                }
                if (alive) {
                    if (needEditable && !n.isEditable()) {
                        AccessibilityNodeInfo e = findEditableInSubtree(n, 0);
                        if (e != null) { r.node = e; return r; }
                    }
                    r.node = n;
                    return r;
                }
                r.err = "序号 [" + idx + "] 对应界面已变化，请重新 ui_observe 再操作。";
                return r;
            }
            r.err = "序号 [" + idx + "] 超出范围（当前界面快照共 " + CACHE.size() + " 个元素），请重新 ui_observe。";
            return r;
        }
        String low = t.toLowerCase(Locale.ROOT);
        AccessibilityNodeInfo best = null;
        int bestScore = 0;
        for (int i = 0; i < CACHE.size(); i++) {
            AccessibilityNodeInfo n = CACHE.get(i);
            try {
                if (needEditable && !n.isEditable()) continue;
                String tx = safeStr(n.getText());
                String ds = safeStr(n.getContentDescription());
                String hn = hintText(n);
                int sc = 0;
                if (tx.equalsIgnoreCase(low)) sc += 6; else if (matches(tx, low)) sc += 3;
                if (ds.equalsIgnoreCase(low)) sc += 5; else if (matches(ds, low)) sc += 2;
                if (!hn.isEmpty() && matches(hn, low)) sc += 2;
                if (sc > 0) {
                    if (needEditable && n.isEditable()) sc += 6;
                    if (n.isClickable()) sc += 1;
                    if (sc > bestScore) { best = n; bestScore = sc; }
                }
            } catch (Throwable ignored) {
            }
        }
        if (best != null) {
            try {
                if (best.refresh()) { r.node = best; return r; }
            } catch (Throwable ignored) {
            }
        }
        AccessibilityNodeInfo root = svc.rootSafe();
        if (root != null) {
            AccessibilityNodeInfo live = findLive(root, low, needEditable, 0, new int[]{0});
            if (live != null) { r.node = live; return r; }
        }
        r.err = "没有找到匹配「" + shortStr(t, 30) + "」的元素" + (needEditable ? "（需要可编辑输入框）" : "") + "，请重新 ui_observe 核对。";
        return r;
    }

    private static AccessibilityNodeInfo findEditableInSubtree(AccessibilityNodeInfo n, int depth) {
        if (n == null || depth > 4) return null;
        try {
            if (n.isEditable()) return n;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                AccessibilityNodeInfo r = findEditableInSubtree(c, depth + 1);
                if (r != null) return r;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static AccessibilityNodeInfo clickableAncestor(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 6 && cur != null; i++) {
            try {
                if (cur.isClickable() && cur.isEnabled()) return cur;
                cur = cur.getParent();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static AccessibilityNodeInfo scrollableAncestor(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 8 && cur != null; i++) {
            try {
                if (cur.isScrollable()) return cur;
                cur = cur.getParent();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static AccessibilityNodeInfo firstScrollable(AccessibilityNodeInfo n, int depth, int[] visited) {
        if (n == null || depth > 30 || visited[0] > 500) return null;
        visited[0]++;
        try {
            if (n.isVisibleToUser() && n.isScrollable()) return n;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo r = firstScrollable(n.getChild(i), depth + 1, visited);
                if (r != null) return r;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static float[] center(AccessibilityNodeInfo n) {
        try {
            Rect rr = new Rect();
            n.getBoundsInScreen(rr);
            if (rr.width() > 0 && rr.height() > 0) return new float[]{rr.centerX(), rr.centerY()};
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String doOne(Context c, UiAccessService svc, JSONObject a) {
        if (Chat.isCancelRequested()) return "失败：用户已取消任务";
        String action = a.optString("action", "").trim().toLowerCase(Locale.ROOT);
        String target = a.optString("target", "").trim();
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int sw = dm.widthPixels, sh = dm.heightPixels;
        try {
            switch (action) {
                case "click": {
                    Res r = resolveTarget(svc, target, false);
                    if (r.node == null) return "失败：" + r.err;
                    boolean enabled = true;
                    try { enabled = r.node.isEnabled(); } catch (Throwable ignored) {}
                    if (!enabled) return "失败：目标元素已禁用，无法点击";
                    boolean ok = false;
                    float[] ctr = center(r.node);
                    // 输入框优先真实点击中心，触发软键盘/搜索页等自然交互
                    boolean editable = false;
                    try { editable = r.node.isEditable(); } catch (Throwable ignored) {}
                    if (editable && ctr != null && svc != null) {
                        try { r.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS); } catch (Throwable ignored) {}
                        ok = svc.clickGesture(ctr[0], ctr[1], 60);
                    } else {
                        AccessibilityNodeInfo cl = clickableAncestor(r.node);
                        if (cl != null) {
                            try { ok = cl.performAction(AccessibilityNodeInfo.ACTION_CLICK); } catch (Throwable ignored) {}
                        }
                        if (!ok && ctr != null && svc != null) ok = svc.clickGesture(ctr[0], ctr[1], 60);
                    }
                    String shown = shortStr(!safeStr(r.node.getText()).isEmpty() ? safeStr(r.node.getText()) : safeStr(r.node.getContentDescription()), 30);
                    if (!ok) return "失败：点击「" + (shown.isEmpty() ? target : shown) + "」没有生效（控件不可点击或界面无响应）";
                    Thread.sleep(380);
                    return "已点击 " + (shown.isEmpty() ? "「" + target + "」" : "「" + shown + "」");
                }
                case "long_press": {
                    Res r = resolveTarget(svc, target, false);
                    if (r.node == null) return "失败：" + r.err;
                    boolean ok = false;
                    AccessibilityNodeInfo cl = clickableAncestor(r.node);
                    if (cl != null) {
                        try { ok = cl.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK); } catch (Throwable ignored) {}
                    }
                    float[] ctr = center(r.node);
                    if (!ok && ctr != null && svc != null) ok = svc.clickGesture(ctr[0], ctr[1], 750);
                    if (!ok) return "失败：长按「" + target + "」没有生效";
                    Thread.sleep(320);
                    return "已长按「" + (target.isEmpty() ? "元素" : shortStr(target, 24)) + "」";
                }
                case "input": {
                    String text = a.optString("text", "");
                    Res r = resolveTarget(svc, target, true);
                    AccessibilityNodeInfo n = r.node;
                    if (n == null) return "失败：" + r.err;
                    AccessibilityNodeInfo ed = n.isEditable() ? n : findEditableInSubtree(n, 0);
                    if (ed == null) return "失败：目标不是可编辑输入框，请重新 ui_observe 选择输入框。";
                    try { ed.performAction(AccessibilityNodeInfo.ACTION_FOCUS); } catch (Throwable ignored) {}
                    try { ed.refresh(); } catch (Throwable ignored) {}
                    Bundle b = new Bundle();
                    b.putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                    boolean ok = false;
                    try { ok = ed.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b); } catch (Throwable ignored) {}
                    if (!ok) {
                        try {
                            AccessibilityNodeInfo p = ed.getParent();
                            if (p != null && p.isEditable()) ok = p.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
                        } catch (Throwable ignored) {}
                    }
                    if (!ok) return "失败：无法向该输入框写入文字（控件可能不支持无障碍设值，可尝试点击后再用输入）";
                    Thread.sleep(200);
                    return "已输入 " + text.length() + " 个字符";
                }
                case "clear_text": {
                    Res r = resolveTarget(svc, target, true);
                    if (r.node == null) return "失败：" + r.err;
                    AccessibilityNodeInfo ed = r.node.isEditable() ? r.node : findEditableInSubtree(r.node, 0);
                    if (ed == null) return "失败：目标不是输入框";
                    Bundle b = new Bundle();
                    b.putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "");
                    boolean ok = false;
                    try { ok = ed.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b); } catch (Throwable ignored) {}
                    if (!ok) return "失败：清空输入框失败";
                    Thread.sleep(150);
                    return "已清空输入框";
                }
                case "scroll": {
                    String dir = a.optString("direction", "down").trim().toLowerCase(Locale.ROOT);
                    boolean forward = dir.equals("down") || dir.equals("right") || dir.equals("forward") || dir.equals("下一页");
                    AccessibilityNodeInfo sc = null;
                    if (!target.isEmpty()) {
                        Res r = resolveTarget(svc, target, false);
                        if (r.node != null) sc = r.node.isScrollable() ? r.node : scrollableAncestor(r.node);
                    } else {
                        for (int i = 0; i < CACHE.size(); i++) {
                            AccessibilityNodeInfo n = CACHE.get(i);
                            try { if (n.isScrollable()) { sc = n; break; } } catch (Throwable ignored) {}
                        }
                        if (sc == null) {
                            AccessibilityNodeInfo root = svc.rootSafe();
                            if (root != null) sc = firstScrollable(root, 0, new int[]{0});
                        }
                    }
                    boolean ok = false;
                    if (sc != null) {
                        try {
                            ok = sc.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                        } catch (Throwable ignored) {}
                    }
                    if (ok) {
                        Thread.sleep(260);
                        if (Chat.isCancelRequested()) return "失败：用户已取消任务";
                        return "已请求" + (forward ? "向下" : "向上") + "滚动列表（若已到列表边界则内容可能不变）";
                    }
                    if (!target.isEmpty()) {
                        // 指定了 target 却找不到可滚动区域时不要退化成全屏盲滑
                        return "失败：没有在「" + shortStr(target, 24) + "」附近找到可滚动区域，未执行手势滑动";
                    }
                    // 回退为手势滑动
                    float x1, y1, x2, y2;
                    if (dir.startsWith("left") || dir.startsWith("左")) { x1 = sw * 0.82f; y1 = sh * 0.5f; x2 = sw * 0.18f; y2 = sh * 0.5f; }
                    else if (dir.startsWith("right") || dir.startsWith("右")) { x1 = sw * 0.18f; y1 = sh * 0.5f; x2 = sw * 0.82f; y2 = sh * 0.5f; }
                    else if (forward) { x1 = sw * 0.5f; y1 = sh * 0.72f; x2 = sw * 0.5f; y2 = sh * 0.28f; }
                    else { x1 = sw * 0.5f; y1 = sh * 0.30f; x2 = sw * 0.5f; y2 = sh * 0.72f; }
                    boolean g = svc.swipeGesture(x1, y1, x2, y2, 300);
                    if (!g) return "失败：当前界面没有可滚动区域，手势滑动也未生效";
                    Thread.sleep(320);
                    return "已手势滚动（" + dir + "）";
                }
                case "tap": {
                    float x = (float) a.optDouble("x", -1), y = (float) a.optDouble("y", -1);
                    if (x < 0 || y < 0 || x > sw - 1 || y > sh - 1) return "失败：坐标超出屏幕（当前可用 0.." + (sw - 1) + " × 0.." + (sh - 1) + "）";
                    boolean ok = svc.clickGesture(x, y, 60);
                    if (!ok) return "失败：点击坐标没有生效";
                    Thread.sleep(200);
                    return "已点击屏幕坐标 (" + Math.round(x) + "," + Math.round(y) + ")";
                }
                case "swipe": {
                    float x1 = (float) a.optDouble("x", -1), y1 = (float) a.optDouble("y", -1);
                    float x2 = (float) a.optDouble("x2", -1), y2 = (float) a.optDouble("y2", -1);
                    if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return "失败：swipe 需要 x、y、x2、y2 屏幕坐标";
                    if (x1 > sw - 1 || y1 > sh - 1 || x2 > sw - 1 || y2 > sh - 1) return "失败：滑动坐标超出屏幕范围";
                    int ms = Math.max(120, Math.min(1500, a.optInt("ms", 300)));
                    boolean ok = svc.swipeGesture(x1, y1, x2, y2, ms);
                    if (!ok) return "失败：滑动手势没有生效";
                    Thread.sleep(260);
                    return "已滑动 (" + Math.round(x1) + "," + Math.round(y1) + ") → (" + Math.round(x2) + "," + Math.round(y2) + ")";
                }
                case "back":
                case "返回": {
                    boolean ok = svc.globalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                    Thread.sleep(280);
                    return ok ? "已返回上一页" : "失败：返回操作未生效";
                }
                case "home":
                case "桌面": {
                    boolean ok = svc.globalAction(AccessibilityService.GLOBAL_ACTION_HOME);
                    Thread.sleep(300);
                    return ok ? "已回到桌面" : "失败：回到桌面未生效";
                }
                case "recents":
                case "多任务": {
                    boolean ok = svc.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS);
                    Thread.sleep(350);
                    return ok ? "已打开最近任务" : "失败：打开最近任务未生效";
                }
                case "wait": {
                    int ms = Math.max(50, Math.min(3000, a.optInt("ms", 400)));
                    Thread.sleep(ms);
                    return "已等待 " + ms + "ms";
                }
                default:
                    return "失败：不支持的 action「" + action + "」（可用 click/long_press/input/clear_text/scroll/swipe/tap/back/home/recents/wait）";
            }
        } catch (Throwable t) {
            if (Chat.isCancelRequested() || t instanceof InterruptedException) {
                if (t instanceof InterruptedException) Thread.currentThread().interrupt();
                return "失败：用户已取消任务";
            }
            return "失败：" + t.getClass().getSimpleName() + " " + (t.getMessage() == null ? "" : t.getMessage());
        }
    }

    public static Tools.Out run(Context c, JSONObject a) {
        if (a == null) a = new JSONObject();
        synchronized (LOCK) {
            if (!UiAccessService.ready()) {
                return fail("无障碍服务未开启：请到 486「设置 → 权限与审核 → 系统权限 → 屏幕操作（无障碍）」或系统无障碍设置里开启「486 屏幕操作」。");
            }
            UiAccessService svc = UiAccessService.INSTANCE;
            boolean observe = a.optBoolean("observe", true);
            String stepsRaw = "";
            try {
                Object sObj = a.opt("steps");
                if (sObj instanceof JSONArray) stepsRaw = sObj.toString();
                else if (sObj != null && sObj != JSONObject.NULL) stepsRaw = String.valueOf(sObj).trim();
            } catch (Throwable ignored) {
            }
            StringBuilder trace = new StringBuilder();
            boolean allOk = true;
            if (!stepsRaw.isEmpty() && stepsRaw.startsWith("[")) {
                JSONArray steps;
                try {
                    steps = new JSONArray(stepsRaw);
                } catch (Exception e) {
                    return fail("失败：steps 不是合法的 JSON 数组");
                }
                if (steps.length() == 0) return fail("失败：steps 为空");
                if (steps.length() > 12) return fail("失败：单次 steps 最多 12 步，请分批执行");
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject st = steps.optJSONObject(i);
                    if (st == null) continue;
                    if (taskStopped(c)) {
                        trace.append("已终止：用户取消了任务\n");
                        allOk = false;
                        break;
                    }
                    String res = doOne(c, svc, st);
                    trace.append(i + 1).append(". ").append(st.optString("action", "?")).append(" → ").append(res).append("\n");
                    if (res.startsWith("失败")) {
                        allOk = false;
                        break;
                    }
                    if (taskStopped(c)) {
                        trace.append("已终止：用户取消了任务（剩余步骤未执行）\n");
                        allOk = false;
                        break;
                    }
                    if (i < steps.length() - 1) {
                        try { Thread.sleep(180); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); trace.append("已终止：用户取消了任务\n"); allOk = false; break; }
                    }
                }
            } else {
                String res = doOne(c, svc, a);
                trace.append(res).append("\n");
                if (res.startsWith("失败")) allOk = false;
            }
            String out = trace.toString().trim();
            if (observe && !taskStopped(c)) {
                try { Thread.sleep(420); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                if (!taskStopped(c)) {
                    int maxN = a.optInt("max_nodes", 70);
                    out += "\n\n" + observeLocked(maxN);
                }
            }
            Tools.Out r = new Tools.Out();
            r.ok = allOk;
            r.text = out;
            return r;
        }
    }

    /** 取消检查：Chat 运行线程的中断标志或当前任务 cancelled 都会让多步操作在当前步骤后立即停止。 */
    private static boolean taskStopped(Context c) {
        return Chat.isCancelRequested();
    }
}