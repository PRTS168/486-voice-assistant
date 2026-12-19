package org.voice486.app;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import com.k2fsa.sherpa.onnx.EndpointConfig;
import com.k2fsa.sherpa.onnx.EndpointRule;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizerResult;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local streaming STT via sherpa-onnx (zipformer int8). */
public class Stt {

    public interface Listener {
        void onPartial(String text);
        void onEndpoint(String text);
        void onIdle();
        void onError(String msg);
    }

    private OnlineRecognizer rec;
    private String dir;

    private static Stt SHARED;
    public static volatile String lastError = "";
    public static volatile String lastDebug = "";

    /** Process-wide shared recognizer (keeps model loaded to make wake latency low). */
    public static synchronized Stt shared(Context c) {
        if (SHARED == null) SHARED = new Stt();
        if (SHARED.init(c)) return SHARED;
        return null;
    }

    public static File findModelDir(Context c) {
        File[] cands = new File[]{new File(c.getExternalFilesDir(null), "stt"), new File(c.getFilesDir(), "stt")};
        for (File d : cands) {
            if (d == null || !d.isDirectory()) continue;
            if (find(d, "encoder") != null && find(d, "decoder") != null && find(d, "joiner") != null) return d;
        }
        return null;
    }

    private static File find(File dir, String prefix) {
        File[] fs = dir.listFiles();
        if (fs == null) return null;
        for (File f : fs) {
            String n = f.getName();
            if (n.contains(prefix) && n.endsWith(".onnx")) {
                if ("tokens".equals(prefix) || !n.contains("int8") || true) {
                    // prefer int8 when present: handled by two-pass below
                }
            }
        }
        File best = null;
        for (File f : fs) {
            String n = f.getName();
            if (n.contains(prefix) && n.endsWith(".onnx")) {
                if (n.contains("int8")) return f;
                if (best == null) best = f;
            }
        }
        return best;
    }

    private static File tokensFile(File dir) {
        File t = new File(dir, "tokens.txt");
        return t.exists() ? t : null;
    }

    /** Load model. Blocks (200-600ms). Returns true on success. */
    public synchronized boolean init(Context c) {
        if (rec != null) return true;
        File d = findModelDir(c);
        if (d == null) return false;
        File enc = find(d, "encoder");
        File dec = find(d, "decoder");
        File joi = find(d, "joiner");
        File tok = tokensFile(d);
        if (enc == null || dec == null || joi == null || tok == null) return false;
        try {
            OnlineTransducerModelConfig tr = new OnlineTransducerModelConfig();
            tr.setEncoder(enc.getAbsolutePath());
            tr.setDecoder(dec.getAbsolutePath());
            tr.setJoiner(joi.getAbsolutePath());

            OnlineModelConfig mc = new OnlineModelConfig();
            mc.setTransducer(tr);
            mc.setTokens(tok.getAbsolutePath());
            mc.setNumThreads(2);
            mc.setProvider("cpu");

            FeatureConfig fc = new FeatureConfig();

            // 更快断句：短暂停顿 1.2 秒即出结果，确认停顿 0.6 秒
            EndpointRule r1 = new EndpointRule(false, 1.2f, 0f);
            EndpointRule r2 = new EndpointRule(true, 0.6f, 0f);
            EndpointRule r3 = new EndpointRule(false, 0f, 30f);
            EndpointConfig ec = new EndpointConfig(r1, r2, r3);

            OnlineRecognizerConfig cfg = new OnlineRecognizerConfig();
            cfg.setFeatConfig(fc);
            cfg.setModelConfig(mc);
            cfg.setEndpointConfig(ec);
            cfg.setEnableEndpoint(true);
            cfg.setDecodingMethod("greedy_search");
            cfg.setMaxActivePaths(4);

            try {
                // null AssetManager => load model files by absolute filesystem path
                rec = new OnlineRecognizer(null, cfg);
            } catch (NullPointerException npe) {
                rec = new OnlineRecognizer(c.getApplicationContext().getAssets(), cfg);
            }
            dir = d.getAbsolutePath();
            return true;
        } catch (Throwable t) {
            rec = null;
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            return false;
        }
    }

    public synchronized void release() {
        try {
            if (rec != null) rec.release();
        } catch (Throwable ignored) {
        }
        rec = null;
    }

    public synchronized String dir() {
        return dir;
    }

    /** Decode a 16k mono PCM16 wav file fully (used for self-test). */
    public synchronized String decodeWav(File wav) throws Exception {
        byte[] all = readAll(wav);
        int dataOff = -1, dataLen = 0, rate = 16000;
        if (all.length < 44) throw new Exception("wav too small");
        if (all[0] != 'R' || all[1] != 'I' || all[2] != 'F' || all[3] != 'F') throw new Exception("not wav");
        int p = 12;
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
        if (dataOff < 0) throw new Exception("no data chunk");
        if (rate != 16000) throw new Exception("need 16000Hz wav, got " + rate);
        int n = dataLen / 2;
        float[] f = new float[n];
        ByteBuffer bb = ByteBuffer.wrap(all, dataOff, dataLen).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) f[i] = bb.getShort() / 32768f;
        OnlineStream s = rec.createStream("");
        s.acceptWaveform(f, 16000);
        s.inputFinished();
        while (rec.isReady(s)) rec.decode(s);
        OnlineRecognizerResult r = rec.getResult(s);
        String text = r.getText();
        try {
            int nt = r.getTokens() == null ? -1 : r.getTokens().length;
            String ts = r.toString();
            if (ts.length() > 180) ts = ts.substring(0, 180);
            lastDebug = "n=" + n + " tokens=" + nt + " " + ts;
        } catch (Throwable ignored) {
        }
        s.release();
        return text;
    }

    private static byte[] readAll(File f) throws Exception {
        InputStream in = new FileInputStream(f);
        byte[] b = new byte[(int) f.length()];
        int off = 0;
        while (off < b.length) {
            int n = in.read(b, off, b.length - off);
            if (n < 0) break;
            off += n;
        }
        in.close();
        return b;
    }

    /** Streaming microphone session. */
    public static class MicSession implements Runnable {
        private final OnlineRecognizer rec;
        private final Listener listener;
        private final int idleMs;
        private final AtomicBoolean running = new AtomicBoolean(true);
        private final AtomicBoolean firstSpeechSeen = new AtomicBoolean(false);
        private Thread th;

        public MicSession(OnlineRecognizer rec, Listener l, int idleMs) {
            this.rec = rec;
            this.listener = l;
            this.idleMs = idleMs;
        }

        public void start() {
            th = new Thread(this, "stt-mic");
            th.start();
        }

        public void stop() {
            running.set(false);
            try {
                if (th != null) th.join(400);
            } catch (InterruptedException ignored) {
            }
        }

        public boolean isRunning() {
            return running.get();
        }

        @Override
        public void run() {
            AudioRecord ar = null;
            try {
                int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                int buf = Math.max(min, 3200 * 2);
                ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf);
                if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                    listener.onError("麦克风初始化失败");
                    return;
                }
                ar.startRecording();
                OnlineStream stream = rec.createStream("");
                short[] sb = new short[1600];
                float[] fb = new float[1600];
                String lastText = "";
                long lastChange = System.currentTimeMillis();
                long startAt = lastChange;
                while (running.get()) {
                    int n = ar.read(sb, 0, sb.length);
                    if (n <= 0) {
                        Thread.sleep(20);
                        continue;
                    }
                    for (int i = 0; i < n; i++) fb[i] = sb[i] / 32768f;
                    stream.acceptWaveform(fb, 16000);
                    while (rec.isReady(stream)) rec.decode(stream);
                    OnlineRecognizerResult res = rec.getResult(stream);
                    String text = res.getText() == null ? "" : res.getText();
                    long now = System.currentTimeMillis();
                    if (!text.equals(lastText)) {
                        lastText = text;
                        lastChange = now;
                        if (!text.isEmpty()) {
                            firstSpeechSeen.set(true);
                            listener.onPartial(text);
                        }
                    }
                    if (rec.isEndpoint(stream)) {
                        String fin = lastText.trim();
                        rec.reset(stream);
                        lastText = "";
                        lastChange = System.currentTimeMillis();
                        if (!fin.isEmpty()) {
                            firstSpeechSeen.set(true);
                            listener.onEndpoint(fin);
                            if (!running.get()) break;
                            startAt = System.currentTimeMillis();
                            continue;
                        }
                    }
                    long since = firstSpeechSeen.get() ? (now - lastChange) : (now - startAt);
                    if (since > idleMs) {
                        listener.onIdle();
                        break;
                    }
                }
                try {
                    ar.stop();
                } catch (Exception ignored) {
                }
                stream.release();
            } catch (SecurityException se) {
                listener.onError("没有麦克风权限");
            } catch (Throwable t) {
                if (running.get()) listener.onError("录音出错：" + t.getClass().getSimpleName());
            } finally {
                running.set(false);
                if (ar != null) {
                    try {
                        ar.release();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    public synchronized MicSession listen(Listener l, int idleMs) {
        if (rec == null) return null;
        MicSession s = new MicSession(rec, l, idleMs);
        s.start();
        return s;
    }
}