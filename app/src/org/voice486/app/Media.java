package org.voice486.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 聊天附件：图片压缩保存；视频在本地用 MediaMetadataRetriever 均匀抽帧，
 * 保存为带时间戳的 JPEG 帧，再由 Chat 以多模态 image_url 内容块发给模型。
 * 不保存原视频、不上传音轨，纯本地处理。
 */
public final class Media {

    private static final String DIR = "attachments";
    private static final int MAX_IMAGE_SIDE = 1568;
    private static final int MAX_FRAME_SIDE = 768;

    private Media() {}

    // ---------- 图片 ----------

    public static JSONObject makeImage(Context c, Uri uri) throws Exception {
        String name = displayName(c, uri);
        ContentResolver cr = c.getContentResolver();
        int orient = ExifInterface.ORIENTATION_NORMAL;
        try (InputStream ex = cr.openInputStream(uri)) {
            if (ex != null) orient = new ExifInterface(ex).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (Throwable ignored) {
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new Exception("无法读取图片");
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new Exception("无法解析图片格式");
        int sample = 1;
        while (bounds.outWidth / sample > MAX_IMAGE_SIDE * 2 || bounds.outHeight / sample > MAX_IMAGE_SIDE * 2) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap bmp;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new Exception("无法读取图片");
            bmp = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bmp == null) throw new Exception("无法解码图片");
        bmp = applyOrientation(bmp, orient);
        bmp = scaleMax(bmp, MAX_IMAGE_SIDE);
        String id = "i" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        File dir = new File(new File(c.getFilesDir(), DIR), id);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new Exception("无法创建附件目录");
        File out = new File(dir, "img_0.jpg");
        saveJpeg(bmp, out, 82);
        int w = bmp.getWidth(), h = bmp.getHeight();
        bmp.recycle();
        String rel = DIR + "/" + id + "/img_0.jpg";
        JSONObject o = new JSONObject();
        o.put("type", "image");
        o.put("kind", "image");
        o.put("name", name);
        o.put("path", rel);
        o.put("w", w);
        o.put("h", h);
        return o;
    }

    // ---------- 视频抽帧 ----------

    /** 抽取 4–12 帧（随视频时长递增），返回 attachments 数组，每项是带时间戳的帧。 */
    public static JSONArray makeVideoFrames(Context c, Uri uri) throws Exception {
        String name = displayName(c, uri);
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        File tmp = null;
        try {
            try {
                mmr.setDataSource(c, uri);
            } catch (Throwable first) {
                // 部分文件管理器返回的 content:// 不支持直接 setDataSource，先复制到缓存再读
                tmp = new File(c.getCacheDir(), "import_" + System.nanoTime() + ".tmp");
                copyUri(c, uri, tmp);
                mmr.setDataSource(tmp.getAbsolutePath());
            }
            long dur = parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION), 0);
            int n = frameCount(dur);
            String vid = "v" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
            File dir = new File(new File(c.getFilesDir(), DIR), vid);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new Exception("无法创建附件目录");
            JSONArray arr = new JSONArray();
            long span = Math.max(0, dur - 80);
            for (int i = 0; i < n; i++) {
                long ts = n <= 1 ? 0 : (long) (span * (double) i / (n - 1));
                Bitmap b = null;
                try {
                    // 优先精确帧：OPTION_CLOSEST_SYNC 会落到最近关键帧，短视频切镜时容易漏画面
                    b = mmr.getFrameAtTime(ts * 1000L, MediaMetadataRetriever.OPTION_CLOSEST);
                } catch (Throwable ignored) {
                }
                if (b == null) {
                    try {
                        b = mmr.getFrameAtTime(ts * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    } catch (Throwable ignored) {
                    }
                }
                if (b == null) {
                    try {
                        b = mmr.getFrameAtTime();
                    } catch (Throwable ignored) {
                    }
                }
                if (b == null) continue;
                Bitmap scaled = scaleMax(b, MAX_FRAME_SIDE);
                if (scaled != b) b.recycle();
                String rel = DIR + "/" + vid + "/f" + i + ".jpg";
                File out = new File(c.getFilesDir(), rel);
                saveJpeg(scaled, out, 78);
                scaled.recycle();
                JSONObject o = new JSONObject();
                o.put("type", "video_frame");
                o.put("kind", "video");
                o.put("name", name);
                o.put("path", rel);
                o.put("ts", ts);
                o.put("index", i);
                o.put("videoId", vid);
                o.put("duration", dur);
                o.put("frames", n);
                arr.put(o);
            }
            if (arr.length() == 0) throw new Exception("没有抽取到可用画面");
            return arr;
        } finally {
            try {
                mmr.release();
            } catch (Throwable ignored) {
            }
            if (tmp != null) {
                try {
                    tmp.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static int frameCount(long durMs) {
        if (durMs <= 4000) return 4;
        if (durMs <= 15000) return 6;
        if (durMs <= 60000) return 8;
        if (durMs <= 180000) return 10;
        return 12;
    }

    // ---------- 请求内容块 / 展示 ----------

    public static boolean hasVideo(JSONArray attachments) {
        if (attachments == null) return false;
        for (int i = 0; i < attachments.length(); i++) {
            JSONObject o = attachments.optJSONObject(i);
            if (o != null && "video_frame".equals(o.optString("type"))) return true;
        }
        return false;
    }

    /** 构造 DeepSeek Chat Completions 的 content 数组（文本 + image_url 块）。 */
    public static JSONArray buildContent(Context c, JSONArray attachments, String userText) {
        JSONArray blocks = new JSONArray();
        String text = userText == null ? "" : userText.trim();
        List<JSONObject> frames = new ArrayList<>();
        List<JSONObject> images = new ArrayList<>();
        if (attachments != null) {
            for (int i = 0; i < attachments.length(); i++) {
                JSONObject o = attachments.optJSONObject(i);
                if (o == null) continue;
                if ("video_frame".equals(o.optString("type"))) frames.add(o);
                else if ("image".equals(o.optString("type"))) images.add(o);
            }
        }
        if (!frames.isEmpty()) {
            JSONObject first = frames.get(0);
            String nm = first.optString("name", "视频");
            long dur = first.optLong("duration", 0);
            putText(blocks, "用户发送了一段视频《" + nm + "》（时长 " + fmtDuration(dur) + "）。以下是从视频中按时间均匀抽取的 "
                    + frames.size() + " 帧画面，每帧前的 [mm:ss] 是它在视频中的时间点（仅画面，无音轨）：");
            for (JSONObject f : frames) {
                long ts = f.optLong("ts", 0);
                putText(blocks, "[" + fmtDuration(ts) + "]");
                JSONObject img = imageBlock(c, f, "low");
                if (img != null) blocks.put(img);
            }
        }
        if (!images.isEmpty()) {
            if (frames.isEmpty() && !text.isEmpty()) putText(blocks, text);
            for (JSONObject im : images) {
                JSONObject img = imageBlock(c, im, "auto");
                if (img != null) blocks.put(img);
            }
        }
        if (!text.isEmpty() && (!frames.isEmpty() || images.isEmpty())) {
            putText(blocks, frames.isEmpty() ? text : ("用户的问题/要求：" + text));
        }
        if (blocks.length() == 0) putText(blocks, text.isEmpty() ? "（空消息）" : text);
        return blocks;
    }

    private static void putText(JSONArray blocks, String text) {
        try {
            JSONObject t = new JSONObject();
            t.put("type", "text");
            t.put("text", text);
            blocks.put(t);
        } catch (Exception ignored) {
        }
    }

    private static JSONObject imageBlock(Context c, JSONObject att, String detail) {
        try {
            String rel = att.optString("path", "");
            File f = attachmentFile(c, rel);
            if (f == null || !f.exists() || f.length() == 0) return null;
            byte[] raw = new byte[(int) f.length()];
            try (InputStream in = new java.io.FileInputStream(f)) {
                int off = 0;
                while (off < raw.length) {
                    int n = in.read(raw, off, raw.length - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            String b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
            JSONObject url = new JSONObject();
            url.put("url", "data:image/jpeg;base64," + b64);
            if (detail != null && !"auto".equals(detail)) url.put("detail", detail);
            JSONObject block = new JSONObject();
            block.put("type", "image_url");
            block.put("image_url", url);
            return block;
        } catch (Throwable t) {
            return null;
        }
    }

    private static File attachmentFile(Context c, String rel) {
        if (rel == null || rel.isEmpty() || rel.contains("..")) return null;
        try {
            File base = new File(c.getFilesDir(), DIR).getCanonicalFile();
            File f = new File(c.getFilesDir(), rel).getCanonicalFile();
            if (!f.getPath().startsWith(base.getPath() + File.separator)) return null;
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 气泡/附件条展示标签：例如「[视频] clip.mp4 · 00:32 · 8 帧」或「[图片] photo.jpg」。 */
    public static String label(JSONArray attachments) {
        if (attachments == null || attachments.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        JSONObject firstVideo = null;
        int videoFrames = 0;
        List<String> imgs = new ArrayList<>();
        for (int i = 0; i < attachments.length(); i++) {
            JSONObject o = attachments.optJSONObject(i);
            if (o == null) continue;
            if ("video_frame".equals(o.optString("type"))) {
                if (firstVideo == null) firstVideo = o;
                videoFrames++;
            } else if ("image".equals(o.optString("type"))) {
                imgs.add(o.optString("name", "图片"));
            }
        }
        if (firstVideo != null) {
            sb.append("[视频] ").append(firstVideo.optString("name", "视频"))
                    .append(" · ").append(fmtDuration(firstVideo.optLong("duration", 0)))
                    .append(" · ").append(videoFrames).append(" 帧");
        }
        for (String nm : imgs) {
            if (sb.length() > 0) sb.append("  ");
            sb.append("[图片] ").append(nm);
        }
        return sb.toString();
    }

    public static String displayUserText(String content, JSONArray attachments) {
        String label = label(attachments);
        String text = content == null ? "" : content.trim();
        if (label.isEmpty()) return text;
        if (text.isEmpty()) return label;
        return label + "\n" + text;
    }

    public static String fmtDuration(long ms) {
        if (ms < 0) ms = 0;
        long total = ms / 1000;
        long m = total / 60;
        long s = total % 60;
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    // ---------- 工具方法 ----------

    private static String displayName(Context c, Uri uri) {
        String name = null;
        try (Cursor cur = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) name = cur.getString(0);
        } catch (Throwable ignored) {
        }
        if (name == null || name.trim().isEmpty()) name = "附件";
        if (name.length() > 60) name = name.substring(0, 57) + "…";
        return name;
    }

    private static void copyUri(Context c, Uri uri, File out) throws Exception {
        try (InputStream in = c.getContentResolver().openInputStream(uri);
             FileOutputStream os = new FileOutputStream(out)) {
            if (in == null) throw new Exception("无法读取文件");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    private static Bitmap applyOrientation(Bitmap src, int orient) {
        Matrix m = new Matrix();
        switch (orient) {
            case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270); break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.postScale(1, -1); break;
            default: return src;
        }
        try {
            Bitmap out = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (out != src) src.recycle();
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    private static Bitmap scaleMax(Bitmap src, int maxSide) {
        int w = src.getWidth(), h = src.getHeight();
        int max = Math.max(w, h);
        if (max <= maxSide) return src;
        float r = maxSide / (float) max;
        int nw = Math.max(1, Math.round(w * r));
        int nh = Math.max(1, Math.round(h * r));
        Bitmap out = Bitmap.createScaledBitmap(src, nw, nh, true);
        if (out != src) src.recycle();
        return out;
    }

    private static void saveJpeg(Bitmap bmp, File out, int quality) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (!bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos)) throw new Exception("图片编码失败");
        File parent = out.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        try (FileOutputStream os = new FileOutputStream(out)) {
            os.write(bos.toByteArray());
            os.flush();
        }
    }

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s);
        } catch (Throwable t) {
            return def;
        }
    }
}