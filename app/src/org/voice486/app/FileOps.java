package org.voice486.app;

import android.content.Context;
import android.os.Environment;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * 通用文件原语：公共存储 /storage/emulated/0 下的列表、读取、信息、搜索（file_read）与写入、追加、删除、移动、复制（file_write）。
 * 需要用户授予“所有文件访问权限”（MANAGE_EXTERNAL_STORAGE）。
 */
public class FileOps {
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

    private static String baseDir() {
        try {
            return Environment.getExternalStorageDirectory().getCanonicalPath();
        } catch (Exception e) {
            return Environment.getExternalStorageDirectory().getAbsolutePath();
        }
    }

    private static boolean hasAllFiles(Context c) {
        try {
            return Environment.isExternalStorageManager();
        } catch (Throwable t) {
            return false;
        }
    }

    private static final String NO_PERM = "尚未授予「所有文件访问权限」：请到 486「设置 → 权限与审核 → 系统权限 → 所有文件访问」点击去开启，开启后再试。";

    private static class P {
        File f;
        String rel;
        String err;
    }

    private static boolean blockedRel(String relLower) {
        return relLower.startsWith("/android/data") || relLower.startsWith("/android/obb")
                || relLower.startsWith("/android/secure") || relLower.startsWith("/android/media")
                || relLower.contains("/.android_secure");
    }

    private static P resolve(String raw) {
        P p = new P();
        String base = baseDir();
        String s = raw == null ? "" : raw.trim().replace('\\', '/');
        if (s.equals("/sdcard")) s = base;
        else if (s.startsWith("/sdcard/")) s = base + s.substring("/sdcard".length());
        else if (s.equals("/storage/emulated/0")) s = base;
        else if (s.startsWith("/storage/emulated/0/")) s = base + s.substring("/storage/emulated/0".length());
        else if (s.equals("/storage/self/primary")) s = base;
        else if (s.startsWith("/storage/self/primary/")) s = base + s.substring("/storage/self/primary".length());
        else if (s.startsWith("/")) {
            if (!(s.equals(base) || s.startsWith(base + "/"))) {
                p.err = "只允许访问公共存储里的文件（可写相对路径如 Download/a.txt，或 /storage/emulated/0/...）";
                return p;
            }
        } else if (!s.isEmpty()) s = base + "/" + s;
        else s = base;
        s = s.replaceAll("/+", "/");
        while (s.length() > 1 && s.endsWith("/")) s = s.substring(0, s.length() - 1);
        try {
            String canon = new File(s).getCanonicalPath();
            String baseCan = new File(base).getCanonicalPath();
            if (!canon.equals(baseCan) && !canon.startsWith(baseCan + "/")) {
                p.err = "路径超出公共存储范围";
                return p;
            }
            String rel = canon.substring(baseCan.length());
            if (blockedRel(rel.toLowerCase(Locale.ROOT))) {
                p.err = "该目录受系统保护（Android/data、Android/obb 等），不允许访问";
                return p;
            }
            p.f = new File(canon);
            p.rel = rel.isEmpty() ? "/" : rel;
            return p;
        } catch (Exception e) {
            p.err = "路径解析失败：" + e.getMessage();
            return p;
        }
    }

    private static String sizeStr(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", n / 1024.0);
        if (n < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", n / 1024.0 / 1024.0);
        return String.format(Locale.ROOT, "%.2f GB", n / 1024.0 / 1024.0 / 1024.0);
    }

    private static boolean looksText(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        String[] bin = {".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".mp3", ".mp4", ".m4a", ".wav", ".flac", ".ogg",
                ".zip", ".rar", ".7z", ".apk", ".jar", ".so", ".dex", ".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".amr", ".aac", ".mkv", ".avi", ".mov"};
        for (String b : bin) if (n.endsWith(b)) return false;
        return true;
    }

    private static String readAction(JSONObject a) throws Exception {
        String action = a.optString("action", "list").trim().toLowerCase(Locale.ROOT);
        String rawPath = a.optString("path", "");
        if (action.equals("list")) {
            P p = resolve(rawPath);
            if (p.err != null) return "失败：" + p.err;
            if (!p.f.exists()) return "失败：路径不存在 " + p.rel;
            if (!p.f.isDirectory()) return "失败：不是文件夹 " + p.rel;
            File[] fs = p.f.listFiles();
            if (fs == null) return "失败：无法读取该文件夹";
            ArrayList<File> list = new ArrayList<>(Arrays.asList(fs));
            list.sort(Comparator.comparing((File f) -> !f.isDirectory()).thenComparing(f -> f.getName().toLowerCase(Locale.ROOT)));
            StringBuilder sb = new StringBuilder();
            sb.append("目录 ").append(p.rel).append(" · ").append(list.size()).append(" 项\n");
            int shown = 0;
            for (File f : list) {
                if (shown >= 100) { sb.append("…（仅显示前 100 项）\n"); break; }
                String nm = f.getName();
                if (nm.equals(".") || nm.equals("..")) continue;
                if (f.isDirectory()) sb.append("[文件夹] ").append(nm).append("/\n");
                else sb.append("[文件] ").append(nm).append("  ").append(sizeStr(f.length())).append("\n");
                shown++;
            }
            return sb.toString().trim();
        }
        if (action.equals("info")) {
            P p = resolve(rawPath);
            if (p.err != null) return "失败：" + p.err;
            if (!p.f.exists()) return "失败：路径不存在 " + p.rel;
            StringBuilder sb = new StringBuilder();
            sb.append("路径：").append(p.rel).append("\n类型：").append(p.f.isDirectory() ? "文件夹" : "文件");
            if (p.f.isFile()) sb.append("\n大小：").append(sizeStr(p.f.length())).append("（").append(p.f.length()).append(" 字节）");
            sb.append("\n修改时间：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(p.f.lastModified())));
            sb.append("\n可读：").append(p.f.canRead()).append(" · 可写：").append(p.f.canWrite());
            return sb.toString();
        }
        if (action.equals("read")) {
            P p = resolve(rawPath);
            if (p.err != null) return "失败：" + p.err;
            if (!p.f.exists()) return "失败：文件不存在 " + p.rel;
            if (p.f.isDirectory()) return "失败：这是文件夹，请用 list 查看目录";
            if (!looksText(p.f)) return "失败：二进制/媒体文件不支持按文本读取（" + p.rel + "）";
            long len = p.f.length();
            if (len > 2 * 1024 * 1024) return "失败：文件超过 2MB（" + sizeStr(len) + "），不支持整文件读取";
            int maxChars = Math.max(200, Math.min(16000, a.optInt("max_chars", 4000)));
            StringBuilder sb = new StringBuilder();
            boolean cut = false;
            try (InputStreamReader r = new InputStreamReader(new FileInputStream(p.f), StandardCharsets.UTF_8)) {
                char[] buf = new char[2048];
                while (sb.length() < maxChars) {
                    if (Chat.isCancelRequested()) return "失败：用户已取消读取";
                    int want = Math.min(buf.length, maxChars - sb.length());
                    int n = r.read(buf, 0, want);
                    if (n <= 0) break;
                    sb.append(buf, 0, n);
                }
                if (sb.length() >= maxChars) {
                    // 再探测一个字符：能读到说明确实被截断，普通 ASCII 与中文都准确
                    cut = r.read() >= 0;
                }
            }
            return "文件 " + p.rel + " · " + sizeStr(len) + "\n---\n" + sb + (cut ? "\n…（已截断，可用 max_chars 调整最多 16000 字）" : "");
        }
        if (action.equals("find")) {
            String q = a.optString("query", "").trim().toLowerCase(Locale.ROOT);
            if (q.isEmpty()) return "失败：find 需要 query（文件名关键词）";
            P p = resolve(rawPath);
            if (p.err != null) return "失败：" + p.err;
            if (!p.f.exists() || !p.f.isDirectory()) return "失败：搜索起点不是文件夹";
            ArrayDeque<Object[]> queue = new ArrayDeque<>();
            queue.add(new Object[]{p.f, 0});
            int visited = 0, found = 0;
            StringBuilder sb = new StringBuilder();
            while (!queue.isEmpty() && visited < 3000 && found < 50) {
                if (Chat.isCancelRequested()) return "失败：用户已取消搜索";
                Object[] cur = queue.poll();
                File dir = (File) cur[0];
                int depth = (Integer) cur[1];
                visited++;
                File[] fs = dir.listFiles();
                if (fs == null) continue;
                for (File f : fs) {
                    String nm = f.getName();
                    String rel = f.getAbsolutePath().substring(baseDir().length());
                    String lowRel = rel.toLowerCase(Locale.ROOT);
                    if (blockedRel(lowRel)) continue;
                    if (lowRel.contains(q)) {
                        sb.append(f.isDirectory() ? "[文件夹] " : "[文件] ").append(rel);
                        if (f.isFile()) sb.append("  ").append(sizeStr(f.length()));
                        sb.append("\n");
                        found++;
                        if (found >= 50) break;
                    }
                    if (f.isDirectory() && depth < 4) queue.add(new Object[]{f, depth + 1});
                }
            }
            if (found == 0) return "在 " + p.rel + " 下没有找到名称包含「" + q + "」的文件（最多搜 4 层、" + visited + " 个目录）";
            return "在 " + p.rel + " 下找到 " + found + " 项（最多显示 50 项）：\n" + sb.toString().trim();
        }
        return "失败：未知 action「" + action + "」（file_read 支持 list/read/info/find）";
    }

    private static int deleteRecursive(File f, boolean[] stopped) {
        if (f == null || !f.exists()) return 0;
        if (Chat.isCancelRequested()) { stopped[0] = true; return 0; }
        int cnt = 0;
        File[] fs = f.listFiles();
        if (fs != null) {
            for (File c : fs) {
                cnt += deleteRecursive(c, stopped);
                if (stopped[0]) return cnt;
            }
        }
        if (f.delete()) cnt++;
        return cnt;
    }

    private static String writeAction(JSONObject a) throws Exception {
        String action = a.optString("action", "write").trim().toLowerCase(Locale.ROOT);
        String rawPath = a.optString("path", "");
        P p = resolve(rawPath);
        if (p.err != null) return "失败：" + p.err;
        String base = baseDir();
        if (p.f.getCanonicalPath().equals(base)) return "失败：不能对公共存储根目录执行此操作";
        if (action.equals("write") || action.equals("append")) {
            if (Chat.isCancelRequested()) return "失败：用户已取消写入";
            String content = a.optString("content", "");
            if (content.getBytes(StandardCharsets.UTF_8).length > 256 * 1024) return "失败：content 超过 256KB 限制";
            if (p.f.exists() && p.f.isDirectory()) return "失败：目标是文件夹";
            File parent = p.f.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) return "失败：无法创建父目录";
            boolean append = action.equals("append");
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(p.f, append), StandardCharsets.UTF_8)) {
                w.write(content);
            }
            return (append ? "已追加 " : "已写入 ") + content.getBytes(StandardCharsets.UTF_8).length + " 字节 → " + p.rel;
        }
        if (action.equals("mkdir")) {
            if (p.f.exists()) return p.f.isDirectory() ? "文件夹已存在：" + p.rel : "失败：同名文件已存在";
            if (!p.f.mkdirs()) return "失败：创建文件夹失败";
            return "已创建文件夹 " + p.rel;
        }
        if (action.equals("delete")) {
            if (!p.f.exists()) return "失败：路径不存在 " + p.rel;
            boolean recursive = a.optBoolean("recursive", false);
            if (p.f.isFile()) {
                if (!p.f.delete()) return "失败：删除文件失败 " + p.rel;
                return "已删除文件 " + p.rel;
            }
            File[] kids = p.f.listFiles();
            if (kids == null) return "失败：无法读取文件夹";
            if (kids.length > 0 && !recursive) return "失败：文件夹非空，确实要递归删除请传 recursive=true";
            if (Chat.isCancelRequested()) return "失败：用户已取消删除";
            boolean[] stopped = {false};
            int n = deleteRecursive(p.f, stopped);
            if (stopped[0] || Chat.isCancelRequested()) return "失败：用户已取消删除（已删除 " + n + " 项，目标可能有残留）";
            return "已删除目录 " + p.rel + "（共 " + n + " 项）";
        }
        if (action.equals("move") || action.equals("copy")) {
            String rawTo = a.optString("to", "");
            if (rawTo.trim().isEmpty()) return "失败：需要 to（目标路径）";
            P q = resolve(rawTo);
            if (q.err != null) return "失败：" + q.err;
            if (!p.f.exists()) return "失败：源路径不存在 " + p.rel;
            if (q.f.exists()) return "失败：目标已存在，拒绝覆盖：" + q.rel;
            File qp = q.f.getParentFile();
            if (qp != null && !qp.exists() && !qp.mkdirs()) return "失败：无法创建目标父目录";
            if (action.equals("move")) {
                if (!p.f.renameTo(q.f)) return "失败：移动失败（可能是跨存储或权限限制）";
                return "已移动 " + p.rel + " → " + q.rel;
            }
            if (!p.f.isFile()) return "失败：copy 只支持单个文件，文件夹请用 move 或逐个处理";
            long len = p.f.length();
            if (len > 100L * 1024 * 1024) return "失败：文件超过 100MB，不通过 copy 复制";
            boolean cancelled = false;
            try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(p.f));
                 BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(q.f))) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (Chat.isCancelRequested()) { cancelled = true; break; }
                    out.write(buf, 0, n);
                }
            }
            if (cancelled) {
                q.f.delete();
                return "失败：用户已取消复制（已清理未完成的临时目标文件）";
            }
            return "已复制 " + p.rel + " → " + q.rel + "（" + sizeStr(len) + "）";
        }
        return "失败：未知 action「" + action + "」（file_write 支持 write/append/mkdir/delete/move/copy）";
    }

    public static Tools.Out read(Context c, JSONObject a) {
        if (!hasAllFiles(c)) return fail(NO_PERM);
        try {
            String res = readAction(a == null ? new JSONObject() : a);
            return res.startsWith("失败") ? fail(res) : ok(res);
        } catch (Throwable t) {
            return fail("失败：" + t.getClass().getSimpleName() + " " + (t.getMessage() == null ? "" : t.getMessage()));
        }
    }

    public static Tools.Out write(Context c, JSONObject a) {
        if (!hasAllFiles(c)) return fail(NO_PERM);
        try {
            String res = writeAction(a == null ? new JSONObject() : a);
            return res.startsWith("失败") ? fail(res) : ok(res);
        } catch (Throwable t) {
            return fail("失败：" + t.getClass().getSimpleName() + " " + (t.getMessage() == null ? "" : t.getMessage()));
        }
    }

    public static boolean hasPermission() {
        return hasAllFiles(null);
    }
}