package org.voice486.app;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 486 直连临时 Root（uid 已在 rootd.allow 授权）：通过 /system/bin/su 执行命令。
 * 负责：检测 root、禁用/恢复 Halo 入口组件、起停电源键(watcher)接管。
 * 所有系统命令统一 runcon 进 u:r:shell:s0（su 的 kernel 域里没有 binder 服务）。
 * 注：语音唤醒不依赖 root —— 走 App 内本地 KWS 前台服务（Kws.java / WakeKwsService.java）。
 */
public class Root {
    public static final String HALO_RC = "com.zte.halo.app/.receiver.UICommandReceiver";
    private static final String CON_SHELL = "runcon u:r:shell:s0 ";
    private static final String DIS_CHECK =
            CON_SHELL + "dumpsys package com.zte.halo.app | awk '/disabledComponents/{f=1} f&&/UICommandReceiver/{print \"YES\"; exit}'";
    private static final String DIS_ENABLE = CON_SHELL + "pm enable --user 0 " + HALO_RC;
    private static final String DIS_DISABLE = CON_SHELL + "pm disable --user 0 " + HALO_RC;

    public static class R {
        public int code = -1;
        public String out = "";
        public boolean timeout = false;
    }

    public static R su(String cmd, long timeoutMs) {
        R r = new R();
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"/system/bin/su", "-c", cmd});
            final Process fp = p;
            final StringBuilder sb = new StringBuilder();
            Thread t = new Thread(() -> {
                try (InputStream in = fp.getInputStream()) {
                    byte[] b = new byte[4096];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        if (sb.length() < 65536) sb.append(new String(b, 0, n, StandardCharsets.UTF_8));
                    }
                } catch (Throwable ignored) {
                }
            }, "su-reader");
            t.setDaemon(true);
            t.start();
            boolean done;
            if (timeoutMs > 0) done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            else { p.waitFor(); done = true; }
            if (!done) {
                r.timeout = true;
                r.code = -2;
                try { p.destroyForcibly(); } catch (Throwable ignored) {}
            } else {
                try { r.code = p.exitValue(); } catch (Throwable ignored) {}
            }
            t.join(600);
            r.out = sb.toString();
        } catch (Throwable t) {
            r.out = "EX:" + t.getClass().getSimpleName() + ":" + t.getMessage();
        } finally {
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) {} }
        }
        return r;
    }

    public static boolean rootOk() {
        R r = su(CON_SHELL + "id -u", 6000);
        return "0".equals(r.out.trim());
    }

    public static boolean receiverDisabled() {
        R r = su(DIS_CHECK, 15000);
        return r.out.contains("YES");
    }

    public static File watchScript(Context c) { return new File(c.getFilesDir(), "voice486_watch.sh"); }
    public static File watchPid(Context c) { return new File(c.getFilesDir(), "voice486_watch.pid"); }
    public static File watchLog(Context c) { return new File(c.getFilesDir(), "voice486_watch.log"); }

    private static String readSmall(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(64, f.length())];
            int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n, StandardCharsets.UTF_8).trim();
        } catch (Throwable t) {
            return "";
        }
    }

    public static boolean watcherAlive(Context c) {
        try {
            String s = readSmall(watchPid(c));
            if (s.isEmpty()) return false;
            for (int i = 0; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return false;
            R r = su(CON_SHELL + "kill -0 " + s + " 2>&1 && echo ALIVE", 5000);
            return r.out.contains("ALIVE");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 仅监听电源键长按 event_Home_Longpressed：
     * 修复：忽略空值/0 值（记录被历史挤出时 poll 返回空），仅在拿到非 0 新 eqt 时触发一次。
     */
    private static String scriptBody(Context c) {
        String pidf = watchPid(c).getAbsolutePath();
        String log = watchLog(c).getAbsolutePath();
        return "#!/system/bin/sh\n"
                + "# 486 power watcher (root, shell domain): 电源键长按(event_Home_Longpressed) -> WakeActivity --es src power\n"
                + "PIDF=\"" + pidf + "\"\n"
                + "LOG=\"" + log + "\"\n"
                + "OLD=$(cat \"$PIDF\" 2>/dev/null)\n"
                + "if [ -n \"$OLD\" ] && [ \"$OLD\" != \"$$\" ] && kill -0 \"$OLD\" 2>/dev/null; then exit 0; fi\n"
                + "echo $$ > \"$PIDF\"\n"
                + "poll() { nice -n 19 dumpsys activity broadcasts 2>/dev/null | awk '\n"
                + "  index($0,\"BroadcastRecord{\")>0 && index($0,\"event_Home_Longpressed/u0\")>0 && p==\"\" { if (match($0,/eqt=[0-9]+/)) p=substr($0,RSTART+4,RLENGTH-4) }\n"
                + "  p!=\"\" { exit }\n"
                + "  END { print p }\n"
                + "'; }\n"
                + "lp=\"\"\n"
                + "echo \"$(date +%s) start lp=$lp\" >> \"$LOG\"\n"
                + "while true; do\n"
                + "  p=$(poll)\n"
                + "  if [ -n \"$p\" ] && [ \"$p\" != \"0\" ]; then\n"
                + "    if [ \"$p\" != \"$lp\" ]; then lp=\"$p\"; echo \"$(date +%s) power eqt=$p\" >> \"$LOG\"; am start --user 0 -n org.voice486.app/.WakeActivity --es src power >> \"$LOG\" 2>&1; fi\n"
                + "  else\n"
                + "    lp=\"\"\n"
                + "  fi\n"
                + "  sz=$(stat -c %s \"$LOG\" 2>/dev/null)\n"
                + "  if [ -n \"$sz\" ] && [ \"$sz\" -gt 65536 ]; then echo \"rotate\" > \"$LOG\"; fi\n"
                + "  sleep 1.0\n"
                + "done\n";
    }

    private static void writeScript(Context c) {
        try (FileOutputStream o = new FileOutputStream(watchScript(c), false)) {
            o.write(scriptBody(c).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    public static void stopWatcher(Context c) {
        try {
            String s = readSmall(watchPid(c));
            if (!s.isEmpty()) {
                boolean digits = true;
                for (int i = 0; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) digits = false;
                if (digits) su(CON_SHELL + "kill " + s + " 2>/dev/null; echo ok", 5000);
            }
            watchPid(c).delete();
        } catch (Throwable ignored) {
        }
    }

    private static boolean startWatcher(Context c) {
        stopWatcher(c); // 避免双实例：先停旧的
        writeScript(c);
        String sp = watchScript(c).getAbsolutePath();
        String lg = watchLog(c).getAbsolutePath();
        String pidf = watchPid(c).getAbsolutePath();
        // detached: setsid + stdout/stderr redirected to log so rootd's handler returns immediately
        String cmd = CON_SHELL + "sh -c 'rm -f " + pidf + "; setsid sh " + sp + " </dev/null >>" + lg + " 2>&1 & echo spawned'";
        su(cmd, 8000);
        for (int i = 0; i < 10; i++) {
            try { Thread.sleep(150); } catch (InterruptedException ignored) {}
            if (watcherAlive(c)) return true;
        }
        return false;
    }

    /** 开启接管：禁用 Halo 入口 + 启动电源键监听。 */
    public static String takeoverOn(Context c) {
        if (!rootOk()) return "Root 不可用：无法接管电源键（语音唤醒不依赖 Root，仍可用）";
        String before = receiverDisabled() ? "早已禁用" : "待禁用";
        R r = su(DIS_DISABLE, 20000);
        String out = r.out == null ? "" : r.out.trim();
        boolean dis = receiverDisabled();
        boolean alive = startWatcher(c);
        if (dis) {
            return "接管已开启：" + (before.equals("早已禁用") ? "Halo 入口保持禁用；" : "Halo 入口已禁用；")
                    + (alive ? "电源键监听运行中。" : "但电源键监听未起来（检查 root）。");
        }
        return "禁用 Halo 入口失败：" + (out.length() > 120 ? out.substring(0, 120) : out);
    }

    /** 切回原生：停止监听 + 恢复 Halo 入口。 */
    public static String takeoverOff(Context c) {
        stopWatcher(c);
        if (!rootOk()) return "Root 不可用：已停止监听，但无法自动恢复 Halo 入口（重启或重获 Root 后再点“切回原生”）";
        su(DIS_ENABLE, 20000);
        boolean dis = receiverDisabled();
        if (!dis) return "已切回原生：Halo 入口已恢复，电源键监听已停止。";
        return "恢复 Halo 入口失败：请重试或重启设备。";
    }

    /** 依据 wanted 偏好与真实系统状态对齐状态；可重复调用（自愈）。必须在线程里跑。 */
    public static void refresh(Context c) {
        boolean root = rootOk();
        boolean dis = false, alive = false;
        boolean wanted = Store.prefs(c).getBoolean("tk_wanted", false);
        String msg;
        if (root) {
            dis = receiverDisabled();
            if (wanted) {
                if (!dis) {
                    su(DIS_DISABLE, 20000);
                    dis = receiverDisabled();
                }
                alive = watcherAlive(c);
                if (dis && !alive) alive = startWatcher(c);
                msg = dis ? (alive ? "已接管：Halo 入口已禁用，电源键监听运行中" : "已接管：Halo 入口已禁用，但电源键监听未运行")
                        : "接管失败：未能禁用 Halo 入口";
            } else {
                if (dis) {
                    su(DIS_ENABLE, 20000);
                    dis = receiverDisabled();
                }
                msg = dis ? "异常：Halo 入口仍处于禁用状态" : "原生模式：未接管，Halo 正常工作";
            }
        } else {
            dis = receiverDisabled();
            alive = false;
            if (wanted) {
                msg = dis ? "Root 未连接：电源键接管仍生效（Halo 入口保持禁用）" : "Root 未连接：原生模式，486 非 Root 功能可用";
            } else {
                msg = dis ? "Root 未连接，但 Halo 入口处于禁用状态：如需恢复原生请重获 Root 后点“切回原生”"
                        : "Root 未连接：原生模式，486 非 Root 功能可用";
            }
        }
        Store.setGuardState(c, root, alive, dis, msg);
    }
}