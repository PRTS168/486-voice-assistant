package org.voice486.guard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 486 hidden guardian. Runs as its own UID (the only UID added to rootd.allow besides existing entries)
 * and talks to the temporary root su. It owns the voice-wake watcher and the reversible Halo entry switch.
 */
public class GuardService extends Service {
    private static final String CH = "v486_guard";
    private static final String HALO = "com.zte.halo.app";
    private static final String HALO_RCV = ".receiver.UICommandReceiver";
    private static final String APP_PKG = "org.voice486.app";
    private static final String APP_RCV = "org.voice486.app.GuardBusReceiver";

    private HandlerThread ht;
    private Handler h;
    private SharedPreferences sp;
    private volatile boolean watcherRunning = false;
    private volatile Process watchProc;
    private final StringBuilder watchLog = new StringBuilder();

    @Override
    public void onCreate() {
        super.onCreate();
        GuardCmdActivity.trace(this, "service onCreate");
        sp = getSharedPreferences("guard", MODE_PRIVATE);
        ht = new HandlerThread("486guard");
        ht.start();
        h = new Handler(ht.getLooper());
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH, "486 守护", NotificationManager.IMPORTANCE_MIN);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("486 守护")
                .setContentText("后台服务运行中（静音）")
                .setOngoing(true)
                .build();
        startForeground(4861, n);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        final String action = intent == null ? "org.voice486.guard.action.STATUS" : intent.getAction();
        h.post(() -> {
            try {
                handle(action);
            } catch (Throwable t) {
                report("内部错误：" + t.getClass().getSimpleName() + " " + t.getMessage());
            }
        });
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void handle(String action) {
        GuardCmdActivity.trace(this, "handle " + action);
        if (action == null) action = "org.voice486.guard.action.STATUS";
        switch (action) {
            case "org.voice486.guard.action.TAKEOVER_ON":
                doTakeoverOn();
                break;
            case "org.voice486.guard.action.TAKEOVER_OFF":
                doTakeoverOff();
                break;
            case "org.voice486.guard.action.STOP":
                stopWatcher();
                report("已停止监听（接管状态保持为：原生）");
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                break;
            default:
                // STATUS + self-heal: if takeover recorded and root is back, ensure watcher runs
                if (rootOk()) {
                    boolean disabled = receiverDisabled();
                    if (disabled && !watcherRunning) {
                        try {
                            writeWatchScript();
                            startWatcher();
                        } catch (Throwable ignored) {
                        }
                    }
                    sp.edit().putBoolean("takeover", disabled).apply();
                    report("状态已刷新");
                } else {
                    report("Root 不可用（等待授权/一键提权）");
                }
        }
    }

    private boolean rootOk() {
        String o = su("runcon u:r:shell:s0 id -u", 6000);
        return o != null && o.trim().equals("0");
    }

    private boolean receiverDisabled() {
        String o = su("runcon u:r:shell:s0 dumpsys package " + HALO + " | grep -A1 disabledComponents", 8000);
        return o != null && o.contains("UICommandReceiver");
    }

    private void doTakeoverOn() {
        if (!rootOk()) {
            report("无法接管：Root 不可用。请确认临时 Root 在线，并在管理器里授权守护 UID。");
            return;
        }
        String out = su("runcon u:r:shell:s0 pm disable --user 0 " + HALO + "/" + HALO_RCV, 10000);
        boolean disabled = receiverDisabled();
        if (!disabled) {
            report("接管失败：Halo 入口未能禁用。" + brief(out));
            return;
        }
        try {
            writeWatchScript();
            startWatcher();
        } catch (Throwable t) {
            report("接管部分完成：入口已禁用，但监听启动失败：" + t.getClass().getSimpleName());
            return;
        }
        sp.edit().putBoolean("takeover", true).apply();
        report("接管已开启：Halo 入口已禁用，语音唤醒监听运行中");
    }

    private void doTakeoverOff() {
        stopWatcher();
        if (!rootOk()) {
            report("无法切回原生：Root 不可用。Halo 入口可能仍处于禁用状态，需恢复 Root 或运行 PC 恢复脚本。");
            return;
        }
        String out = su("runcon u:r:shell:s0 pm enable --user 0 " + HALO + "/" + HALO_RCV, 10000);
        boolean disabled = receiverDisabled();
        sp.edit().putBoolean("takeover", disabled).apply();
        if (disabled) report("切回失败：Halo 入口仍为禁用状态。" + brief(out));
        else report("已切回原生：Halo 语音/电源键入口已恢复");
    }

    private static String brief(String s) {
        if (s == null) return "";
        s = s.trim().replace('\n', ' ');
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

    private void writeWatchScript() throws Exception {
        String dir = getFilesDir().getAbsolutePath();
        String script = ""
                + "#!/system/bin/sh\n"
                + "# 486 voice wake watcher (root, shell ctx). Trigger: new OLA_VOICE_KEY broadcast record.\n"
                + "PKG=" + APP_PKG + "\n"
                + "DIR=" + dir + "\n"
                + "LOG=$DIR/watch.log\n"
                + "echo $$ > $DIR/watch.pid\n"
                + "echo \"start $(date +%H:%M:%S) pid=$$\" > $LOG\n"
                + "latest() {\n"
                + "  dumpsys activity broadcasts 2>/dev/null | grep -m1 -E 'BroadcastRecord\\{[0-9a-f]+ com\\.zte\\.halo\\.app\\.action\\.OLA_VOICE_KEY' | sed -n 's/.*eqt=\\([0-9][0-9]*\\).*/\\1/p'\n"
                + "}\n"
                + "last=$(latest)\n"
                + "[ -z \"$last\" ] && last=0\n"
                + "echo \"baseline=$last\" >> $LOG\n"
                + "while true; do\n"
                + "  cur=$(latest)\n"
                + "  if [ -n \"$cur\" ] && [ \"$cur\" != \"$last\" ]; then\n"
                + "    newer=0\n"
                + "    if [ \"$last\" = \"0\" ]; then newer=1; elif [ \"$cur\" -gt \"$last\" ] 2>/dev/null; then newer=1; fi\n"
                + "    if [ \"$newer\" = \"1\" ]; then\n"
                + "      if [ \"$last\" != \"0\" ]; then\n"
                + "        echo \"$(date +%H:%M:%S) wake eqt=$cur\" >> $LOG\n"
                + "        am start --user 0 -n $PKG/.WakeActivity --es src voice --ez from_watch true >> $LOG 2>&1\n"
                + "      fi\n"
                + "      last=$cur\n"
                + "    fi\n"
                + "  fi\n"
                + "  sleep 0.6\n"
                + "done\n";
        File f = new File(getFilesDir(), "voice486_watch.sh");
        FileOutputStream os = new FileOutputStream(f);
        os.write(script.getBytes(StandardCharsets.UTF_8));
        os.close();
        f.setReadable(true, false);
    }

    private void startWatcher() throws Exception {
        if (watchProc != null) {
            try {
                watchProc.destroy();
            } catch (Throwable ignored) {
            }
            watchProc = null;
        }
        String sh = new File(getFilesDir(), "voice486_watch.sh").getAbsolutePath();
        ProcessBuilder pb = new ProcessBuilder("su", "-c", "runcon u:r:shell:s0 sh " + sh);
        pb.redirectErrorStream(true);
        final Process p = pb.start();
        watchProc = p;
        watcherRunning = true;
        Thread reader = new Thread(() -> {
            try {
                BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) {
                    synchronized (watchLog) {
                        watchLog.append(line).append('\n');
                        if (watchLog.length() > 3000) watchLog.delete(0, watchLog.length() - 2000);
                    }
                }
            } catch (Throwable ignored) {
            }
        }, "guard-out");
        reader.setDaemon(true);
        reader.start();
        Thread waiter = new Thread(() -> {
            int rc = -1;
            try {
                rc = p.waitFor();
            } catch (Throwable ignored) {
            }
            watcherRunning = false;
            report("监听进程已退出 rc=" + rc + " " + tailLog());
        }, "guard-wait");
        waiter.setDaemon(true);
        waiter.start();
    }

    private String tailLog() {
        synchronized (watchLog) {
            String s = watchLog.toString().trim().replace('\n', ' ');
            return s.length() > 120 ? s.substring(s.length() - 120) : s;
        }
    }

    private void stopWatcher() {
        watcherRunning = false;
        try {
            File pidf = new File(getFilesDir(), "watch.pid");
            su("runcon u:r:shell:s0 sh -c \"kill $(cat " + pidf.getAbsolutePath() + ") 2>/dev/null\"", 5000);
            pidf.delete();
        } catch (Throwable ignored) {
        }
        Process p = watchProc;
        watchProc = null;
        if (p != null) {
            try {
                p.destroy();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Runs su -c cmd, returns merged stdout (or null on timeout/error). */
    private String su(String cmd, int timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            final Process fp = p;
            final StringBuilder sb = new StringBuilder();
            Thread rd = new Thread(() -> {
                try (InputStream in = fp.getInputStream()) {
                    byte[] b = new byte[4096];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        if (sb.length() < 65536) sb.append(new String(b, 0, n, StandardCharsets.UTF_8));
                    }
                } catch (Throwable ignored) {
                }
            });
            rd.setDaemon(true);
            rd.start();
            boolean fin = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!fin) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
                return null;
            }
            rd.join(500);
            return sb.toString();
        } catch (Throwable t) {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
            return null;
        }
    }

    private void report(String msg) {
        GuardCmdActivity.trace(this, "report: " + msg);
        boolean root = rootOk();
        boolean disabled = root && receiverDisabled();
        if (root) {
            boolean was = sp.getBoolean("takeover", false);
            if (disabled != was) sp.edit().putBoolean("takeover", disabled).apply();
        }
        boolean takeover = root ? disabled : sp.getBoolean("takeover", false);
        sendState(root, watcherRunning, takeover, msg);
    }

    private void sendState(boolean root, boolean watcher, boolean takeover, String msg) {
        try {
            Intent i = new Intent("org.voice486.guard.STATE");
            i.setClassName(APP_PKG, APP_RCV);
            i.putExtra("root", root);
            i.putExtra("watcher", watcher);
            i.putExtra("takeover", takeover);
            i.putExtra("msg", msg == null ? "" : msg);
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        stopWatcher();
        super.onDestroy();
    }
}