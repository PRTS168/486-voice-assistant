package org.voice486.app;

import android.content.Context;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotter;
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotterResult;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** 本地离线语音唤醒（sherpa-onnx KeywordSpotter，不需要 root）。唤醒词：小星小星。 */
public class Kws {
    public static final String WAKE_WORD = "小星小星";
    public static final String KEYWORD_LINE = "x iǎo x īng x iǎo x īng @小星小星\n";
    public static volatile String lastError = "";
    public static volatile String lastState = "未启动";
    public static volatile boolean paused = false;
    public static volatile boolean running = false;
    public static volatile long lastWakeAt = 0;

    public static void note(android.content.Context c, String msg) {
        try {
            Store.prefs(c).edit().putString("kws_dbg", new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date()) + " " + msg).apply();
        } catch (Throwable ignored) {}
    }

    public static File modelDir(Context c) {
        File a = new File(c.getExternalFilesDir(null), "kws");
        if (hasModel(a)) return a;
        File b = new File(c.getFilesDir(), "kws");
        if (hasModel(b)) return b;
        return null;
    }

    private static boolean hasModel(File d) {
        if (d == null || !d.isDirectory()) return false;
        File[] fs = d.listFiles();
        if (fs == null) return false;
        boolean e = false, de = false, j = false, t = false;
        for (File f : fs) {
            String n = f.getName();
            if (n.startsWith("encoder") && n.endsWith(".onnx")) e = true;
            if (n.startsWith("decoder") && n.endsWith(".onnx")) de = true;
            if (n.startsWith("joiner") && n.endsWith(".onnx")) j = true;
            if ("tokens.txt".equals(n)) t = true;
        }
        return e && de && j && t;
    }

    private static File pick(File d, String prefix) {
        File[] fs = d.listFiles();
        if (fs == null) return null;
        File best = null;
        for (File f : fs) {
            String n = f.getName();
            if (n.startsWith(prefix) && n.endsWith(".onnx")) {
                if (n.contains("int8")) return f;
                if (best == null) best = f;
            }
        }
        return best;
    }

    /** 写入/校正关键词文件，返回 keywords.txt 绝对路径。 */
    public static String ensureKeywords(File dir) throws Exception {
        File kf = new File(dir, "keywords.txt");
        String want = KEYWORD_LINE;
        boolean ok = false;
        if (kf.exists()) {
            try {
                byte[] b = new byte[(int) kf.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(kf);
                int n = in.read(b);
                in.close();
                String cur = new String(b, 0, Math.max(0, n), StandardCharsets.UTF_8);
                ok = cur.contains("@小星小星");
            } catch (Exception ignored) {
            }
        }
        if (!ok) {
            FileOutputStream o = new FileOutputStream(kf, false);
            o.write(want.getBytes(StandardCharsets.UTF_8));
            o.close();
        }
        return kf.getAbsolutePath();
    }

    /** 加载 KeywordSpotter，失败返回 null 并写 lastError。 */
    public static KeywordSpotter load(Context c) {
        try {
            File d = modelDir(c);
            if (d == null) {
                lastError = "未找到 KWS 模型目录（kws/ 下缺 encoder/decoder/joiner/tokens）";
                return null;
            }
            File enc = pick(d, "encoder"), dec = pick(d, "decoder"), joi = pick(d, "joiner");
            File tok = new File(d, "tokens.txt");
            if (enc == null || dec == null || joi == null || !tok.exists()) {
                lastError = "KWS 模型文件不完整";
                return null;
            }
            String kw = ensureKeywords(d);
            OnlineTransducerModelConfig tr = new OnlineTransducerModelConfig();
            tr.setEncoder(enc.getAbsolutePath());
            tr.setDecoder(dec.getAbsolutePath());
            tr.setJoiner(joi.getAbsolutePath());
            OnlineModelConfig mc = new OnlineModelConfig();
            mc.setTransducer(tr);
            mc.setTokens(tok.getAbsolutePath());
            mc.setNumThreads(1);
            mc.setProvider("cpu");
            FeatureConfig fc = new FeatureConfig();
            KeywordSpotterConfig cfg = new KeywordSpotterConfig();
            cfg.setFeatConfig(fc);
            cfg.setModelConfig(mc);
            cfg.setMaxActivePaths(4);
            cfg.setKeywordsFile(kw);
            cfg.setKeywordsScore(1.5f);
            cfg.setKeywordsThreshold(0.25f);
            cfg.setNumTrailingBlanks(0);
            KeywordSpotter ks = new KeywordSpotter(null, cfg);
            lastError = "";
            lastState = "模型已加载";
            android.util.Log.i("486KWS", "KeywordSpotter loaded: " + enc.getName());
            return ks;
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            android.util.Log.e("486KWS", "Kws.load failed", t);
            return null;
        }
    }

    public static String resultKeyword(KeywordSpotter ks, OnlineStream stream) {
        try {
            KeywordSpotterResult r = ks.getResult(stream);
            if (r == null) return "";
            String k = r.getKeyword();
            return k == null ? "" : k.trim();
        } catch (Throwable t) {
            return "";
        }
    }
}