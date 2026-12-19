package org.voice486.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

import com.k2fsa.sherpa.onnx.KeywordSpotter;
import com.k2fsa.sherpa.onnx.OnlineStream;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 486 本地语音唤醒前台服务（麦克风常驻，无需 root）：
 * 监听「小星小星」→ 震动 + 唤醒提示音 → 打开 WakeActivity（半悬浮语音面板）。
 * 与原生 Halo 唤醒互不干扰；不接管时原生照常工作。
 */
public class WakeKwsService extends Service {
    private static final String CH = "v486_kws";
    private static final int NID = 48601;
    private volatile boolean stop = false;
    private Thread th;
    private PowerManager.WakeLock wl;
    private KeywordSpotter spotter;
    private AudioRecord ar;
    private final Handler main = new Handler(Looper.getMainLooper());

    public static volatile boolean alive = false;

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, WakeKwsService.class);
            c.startForegroundService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void stop(Context c) {
        try {
            c.stopService(new Intent(c, WakeKwsService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        alive = true;
        Kws.running = true;
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH, "语音唤醒监听", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("486 在后台听唤醒词「" + Kws.WAKE_WORD + "」");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("486 正在听「" + Kws.WAKE_WORD + "」")
                .setContentText("说出唤醒词即可唤起语音助手")
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
        startForeground(NID, n);
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voice486:kws");
            wl.setReferenceCounted(false);
            wl.acquire();
        } catch (Throwable ignored) {
        }
        th = new Thread(this::loop, "kws-loop");
        th.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        alive = false;
        Kws.running = false;
        stop = true;
        releaseAudio();
        try {
            if (th != null) th.join(500);
        } catch (Throwable ignored) {
        }
        try {
            if (spotter != null) spotter.release();
        } catch (Throwable ignored) {
        }
        spotter = null;
        try {
            if (wl != null && wl.isHeld()) wl.release();
        } catch (Throwable ignored) {
        }
        Kws.lastState = "已停止";
        super.onDestroy();
    }

    private synchronized void releaseAudio() {
        AudioRecord a = ar;
        ar = null;
        if (a != null) {
            try { a.stop(); } catch (Throwable ignored) {}
            try { a.release(); } catch (Throwable ignored) {}
        }
    }

    private void loop() {
        Kws.lastState = "加载模型…";
        spotter = Kws.load(this);
        android.util.Log.i("486KWS", "load result=" + (spotter != null) + " err=" + Kws.lastError); Kws.note(this, "load=" + (spotter != null) + " " + Kws.lastError);
        if (spotter == null) {
            Kws.lastState = "模型加载失败：" + Kws.lastError;
            return;
        }
        Kws.lastState = "监听中";
        android.util.Log.i("486KWS", "listening loop started"); Kws.note(this, "listening");

        short[] sb = new short[1600];
        float[] fb = new float[1600];
        int peak = 0, dbgCnt = 0;
        OnlineStream stream = null;
        while (!stop) {
            if (Kws.paused) {
                releaseAudio();
                if (stream != null) { try { stream.release(); } catch (Throwable ignored) {} stream = null; }
                try { Thread.sleep(120); } catch (InterruptedException e) { break; }
                continue;
            }
            try {
                String feedFile = Store.prefs(this).getString("kws_feed", "");
                if (feedFile != null && !feedFile.isEmpty()) {
                    Store.prefs(this).edit().putString("kws_feed", "").apply();
                    feedWav(spotter, feedFile);
                    continue;
                }
                if (ar == null) {
                    int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                    int buf = Math.max(min, 3200 * 2);
                    ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf);
                    if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                        Kws.lastError = "麦克风初始化失败";
                        Kws.lastState = "麦克风不可用";
                        releaseAudio();
                        Thread.sleep(1500);
                        continue;
                    }
                    ar.startRecording();
                    if (stream != null) { try { stream.release(); } catch (Throwable ignored) {} }
                    stream = spotter.createStream("");
                    Kws.lastState = "监听中";
                }
                int n = ar.read(sb, 0, sb.length);
                if (n <= 0) {
                    Thread.sleep(20);
                    continue;
                }
                int pk = 0;
                for (int i = 0; i < n; i++) { fb[i] = sb[i] / 32768f; int a = Math.abs(sb[i]); if (a > pk) pk = a; }
                if (pk > peak) peak = pk;
                if (++dbgCnt >= 8) {
                    dbgCnt = 0;
                    if (peak > 0) Store.prefs(this).edit().putString("kws_peak", peak + " @" + System.currentTimeMillis() / 1000L).apply();
                    peak = 0;
                }
                stream.acceptWaveform(fb, 16000);
                while (spotter.isReady(stream)) spotter.decode(stream);
                String kw = Kws.resultKeyword(spotter, stream);
                if (kw != null && !kw.isEmpty()) {
                    android.util.Log.i("486KWS", "keyword detected: " + kw); Kws.note(this, "DETECT " + kw);
                    try { spotter.reset(stream); } catch (Throwable ignored) {}
                    onWake(kw);
                }
            } catch (Throwable t) {
                if (stop) break;
                Kws.lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                android.util.Log.w("486KWS", "loop error: " + Kws.lastError); Kws.note(this, "loopErr " + Kws.lastError);
                releaseAudio();
                try { Thread.sleep(500); } catch (InterruptedException e) { break; }
            }
        }
        releaseAudio();
        if (stream != null) { try { stream.release(); } catch (Throwable ignored) {} }
    }

    /** 调试自检：把 16k 单声道 PCM16 wav 当作麦克风输入喂给 KeywordSpotter，验证识别→唤醒链路。 */
    private void feedWav(KeywordSpotter sp, String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists()) { Kws.note(this, "feed missing " + path); return; }
            byte[] all = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int off = 0, r;
            while (off < all.length && (r = in.read(all, off, all.length - off)) > 0) off += r;
            in.close();
            int p = 12, dataOff = -1, dataLen = 0, rate = 16000;
            while (p + 8 <= all.length) {
                String id = new String(all, p, 4, "US-ASCII");
                int sz = (all[p + 4] & 0xff) | ((all[p + 5] & 0xff) << 8) | ((all[p + 6] & 0xff) << 16) | ((all[p + 7] & 0xff) << 24);
                if ("fmt ".equals(id)) {
                    rate = (all[p + 12] & 0xff) | ((all[p + 13] & 0xff) << 8) | ((all[p + 14] & 0xff) << 16) | ((all[p + 15] & 0xff) << 24);
                } else if ("data".equals(id)) {
                    dataOff = p + 8;
                    dataLen = Math.min(sz, all.length - dataOff);
                    break;
                }
                p += 8 + sz + (sz & 1);
            }
            if (dataOff < 0 || rate != 16000) { Kws.note(this, "feed bad wav rate=" + rate); return; }
            int n = dataLen / 2;
            Kws.note(this, "feed start n=" + n);
            OnlineStream s = sp.createStream("");
            float[] fb = new float[1600];
            for (int i = 0; i < n; i += 1600) {
                int m = Math.min(1600, n - i);
                for (int k = 0; k < m; k++) {
                    int idx = dataOff + (i + k) * 2;
                    short v = (short) ((all[idx] & 0xff) | (all[idx + 1] << 8));
                    fb[k] = v / 32768f;
                }
                s.acceptWaveform(fb, 16000);
                while (sp.isReady(s)) sp.decode(s);
                String kw = Kws.resultKeyword(sp, s);
                if (kw != null && !kw.isEmpty()) {
                    Kws.note(this, "feed DETECT " + kw + " at " + (i / 16000.0) + "s");
                    try { sp.reset(s); } catch (Throwable ignored) {}
                    s.release();
                    onWake(kw);
                    return;
                }
                try { Thread.sleep(60); } catch (InterruptedException ignored) {}
            }
            s.release();
            Kws.note(this, "feed no detect");
        } catch (Throwable t) {
            Kws.note(this, "feed err " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    private void onWake(String kw) {
        long now = System.currentTimeMillis();
        if (now - Kws.lastWakeAt < 2500) return;
        Kws.lastWakeAt = now;
        Kws.paused = true; // 让出麦克风给 WakeActivity
        Kws.lastState = "已唤醒 " + kw;
        android.util.Log.i("486KWS", "onWake -> launching WakeActivity"); Kws.note(this, "onWake " + kw);
        final Context app = getApplicationContext();
        main.post(() -> {
            try {
                if (Store.wakeVibrate(app)) {
                    Vibrator v = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
                    if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE));
                }
            } catch (Throwable ignored) {
            }
            try {
                if (Store.wakeSound(app)) playWakeSound(app);
            } catch (Throwable ignored) {
            }
            try {
                Intent i = new Intent(app, WakeActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                i.putExtra("src", "voice");
                app.startActivity(i);
            } catch (Throwable t) {
                Kws.paused = false;
            }
            // 兜底：若 25 秒后仍未恢复（活动未正常结束），自动恢复监听
            main.postDelayed(() -> {
                if (Kws.paused && System.currentTimeMillis() - Kws.lastWakeAt >= 25000) Kws.paused = false;
            }, 25000);
        });
    }

    private static void playWakeSound(Context app) {
        try {
            File f = new File(app.getFilesDir(), "wake_chime.mp3");
            if (!f.exists() || f.length() == 0) {
                InputStream in = app.getAssets().open("sounds/tts_wakeup_zai.mp3");
                FileOutputStream out = new FileOutputStream(f);
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                out.close();
                in.close();
            }
            MediaPlayer mp = new MediaPlayer();
            mp.setDataSource(f.getAbsolutePath());
            mp.setVolume(1f, 1f);
            mp.setOnCompletionListener(MediaPlayer::release);
            mp.prepare();
            mp.start();
        } catch (Throwable ignored) {
        }
    }
}