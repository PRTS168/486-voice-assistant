package org.voice486.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Root 档位：分类能力包（仅白名单 typed ops，无任意 shell）。
 * 每个改动 op：先读原值 -> 执行 -> 存改动记录 -> 可一键分项恢复。
 * 所有参数在本类内重新校验/夹取，模型输出永远只当不可信输入。
 */
public class RootOps {
    private static final String CON = "runcon u:r:shell:s0 ";
    private static final String[] GOVS = {"walt", "schedutil", "performance", "conservative", "powersave"};
    private static final String[] POLICY_DIRS = {
            "/sys/devices/system/cpu/cpufreq/policy0",
            "/sys/devices/system/cpu/cpufreq/policy4",
            "/sys/devices/system/cpu/cpufreq/policy7",
    };
    private static final String[] POLICY_NAMES = {"小核", "中核", "大核"};

    public static class Result {
        public boolean ok;
        public String text;
        public String explain = "";
        public boolean hardDenied = false;
    }

    private static String sh(String inner) {
        return CON + "sh -c '" + inner + "'";
    }

    private static String readNode(String path) {
        Root.R r = Root.su(CON + "cat " + path, 6000);
        return r.out == null ? "" : r.out.trim();
    }

    private static long num(String s, long def) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static class Pol {
        String dir;
        String name;
        long min, max, cmin, cmax;
        String gov, govs;
    }

    private static List<Pol> readPolicies() {
        List<Pol> list = new ArrayList<>();
        for (int i = 0; i < POLICY_DIRS.length; i++) {
            Pol p = new Pol();
            p.dir = POLICY_DIRS[i];
            p.name = POLICY_NAMES[i];
            p.min = num(readNode(p.dir + "/scaling_min_freq"), 0);
            p.max = num(readNode(p.dir + "/scaling_max_freq"), 0);
            p.cmin = num(readNode(p.dir + "/cpuinfo_min_freq"), 0);
            p.cmax = num(readNode(p.dir + "/cpuinfo_max_freq"), 0);
            p.gov = readNode(p.dir + "/scaling_governor");
            p.govs = readNode(p.dir + "/scaling_available_governors");
            if (p.cmax <= 0) continue; // 该设备没有这个 policy
            if (p.min <= 0) p.min = p.cmin;
            if (p.max <= 0) p.max = p.cmax;
            list.add(p);
        }
        return list;
    }

    private static boolean govAllowed(Pol p, String g) {
        boolean inWhite = false;
        for (String x : GOVS) if (x.equals(g)) inWhite = true;
        if (!inWhite) return false;
        if (p.govs != null && !p.govs.isEmpty()) return (" " + p.govs + " ").contains(" " + g + " ");
        return true;
    }

    public static Result exec(Context c, String op, JSONObject args) {
        Result out = new Result();
        if (!RootOps.isRootOp(op)) {
            out.text = "不是 Root 能力包里的 op";
            return out;
        }
        // Root 档位开关：关闭时拒绝新的改动类操作（cpu_set / mem_drop）。
        // 但“恢复”和只读查询属于回退/诊断能力，任何时候都要能用（例如切回聊天降为基础权限后仍可一键恢复）。
        boolean recovery = isRestoreOp(op);
        boolean readonly = "root_status".equals(op) || "cpu_info".equals(op);
        if (!recovery && !readonly && !Store.rootTierOn(c)) {
            Store.audit(c, "deny", op + " 拒绝：Root 档位未打开");
            out.text = "已拒绝：Root 档位未打开（请先在工作模式→权限页打开 Root 档位）";
            out.hardDenied = true;
            return out;
        }
        try {
            switch (op) {
                case "root_status": return status(c, args);
                case "cpu_info": return cpuInfo(c, args);
                case "cpu_set": return cpuSet(c, args);
                case "cpu_restore": return restoreOne(c, args);
                case "cpu_restore_all": return restoreAll(c, args);
                case "mem_drop": return memDrop(c, args);
                default:
                    out.text = "未知 Root op";
                    return out;
            }
        } catch (Throwable t) {
            out.text = "执行失败：" + t.getClass().getSimpleName() + " " + t.getMessage();
            Store.audit(c, "root", op + " 异常 " + t.getClass().getSimpleName());
            return out;
        }
    }

    public static boolean isRootOp(String op) {
        return "root_status".equals(op) || "cpu_info".equals(op) || "cpu_set".equals(op)
                || "cpu_restore".equals(op) || "cpu_restore_all".equals(op) || "mem_drop".equals(op);
    }

    /** 恢复类操作（只把已记录的参数还原为原值）：不受当前权限档位限制，是安全回退通道。 */
    public static boolean isRestoreOp(String op) {
        return "cpu_restore".equals(op) || "cpu_restore_all".equals(op);
    }

    // ---- 只读 ----
    private static Result status(Context c, JSONObject a) {
        Result r = new Result();
        boolean root = Root.rootOk();
        String up = readNode("/proc/uptime");
        String load = readNode("/proc/loadavg");
        StringBuilder sb = new StringBuilder();
        sb.append("root=").append(root ? "在线" : "不在线");
        sb.append("；uptime=").append(up.split("\\s+")[0]).append("s");
        sb.append("；load=").append(load.trim());
        r.ok = root;
        r.text = sb.toString();
        r.explain = "读取 Root 状态与系统负载";
        Store.audit(c, "root", "root_status → " + r.text);
        return r;
    }

    private static Result cpuInfo(Context c, JSONObject a) {
        Result r = new Result();
        List<Pol> ps = readPolicies();
        if (ps.isEmpty()) {
            r.text = "读取不到 cpufreq 节点";
            return r;
        }
        StringBuilder sb = new StringBuilder();
        for (Pol p : ps) {
            sb.append(p.name).append("(").append(p.dir.substring(p.dir.lastIndexOf('/') + 1)).append(")：")
                    .append(p.min / 1000).append("–").append(p.max / 1000).append(" MHz，调速器 ")
                    .append(p.gov).append("（硬件范围 ").append(p.cmin / 1000).append("–").append(p.cmax / 1000).append(" MHz）\n");
        }
        r.ok = true;
        r.text = sb.toString().trim();
        r.explain = "读取三簇 CPU 频率与调速器";
        return r;
    }

    // ---- 改频 ----
    private static Result cpuSet(Context c, JSONObject a) {
        Result r = new Result();
        String cluster = a.optString("cluster", "all");
        String gov = a.optString("governor", "");
        long maxKhz = a.has("max_mhz") ? a.optLong("max_mhz", 0) : 0;
        long minKhz = a.has("min_mhz") ? a.optLong("min_mhz", 0) : 0;
        boolean any = false;
        if (gov != null && !gov.isEmpty()) {
            boolean ok = false;
            for (String g : GOVS) if (g.equals(gov)) ok = true;
            if (!ok) {
                r.hardDenied = true;
                r.text = "参数被拒绝：governor 只允许 " + String.join("/", GOVS);
                Store.audit(c, "deny", "cpu_set governor 非法参数");
                return r;
            }
            any = true;
        }
        if (maxKhz != 0 || minKhz != 0) any = true;
        if (!any) {
            r.text = "没给要改的参数（governor / max_mhz / min_mhz）";
            return r;
        }
        List<Pol> ps = readPolicies();
        if (ps.isEmpty()) {
            r.text = "读取不到 cpufreq 节点";
            return r;
        }
        StringBuilder explain = new StringBuilder();
        JSONArray origArr = new JSONArray();
        StringBuilder cmds = new StringBuilder();
        try {
            for (int i = 0; i < ps.size(); i++) {
                Pol p = ps.get(i);
                if (!"all".equals(cluster)) {
                    if ("little".equals(cluster) && i != 0) continue;
                    if ("mid".equals(cluster) && i != 1) continue;
                    if ("big".equals(cluster) && i != 2) continue;
                }
                long newMax = p.max, newMin = p.min;
                if (maxKhz > 0) {
                    long want = maxKhz * 1000L;
                    newMax = Math.max(p.cmin, Math.min(p.cmax, want));
                    if (newMax < newMin) newMin = newMax;
                }
                if (minKhz > 0) {
                    long want = minKhz * 1000L;
                    newMin = Math.max(p.cmin, Math.min(p.cmax, want));
                    if (newMin > newMax) newMax = newMin;
                }
                String newGov = p.gov;
                if (gov != null && !gov.isEmpty()) {
                    if (!govAllowed(p, gov)) {
                        continue; // 该簇不支持这个调速器
                    }
                    newGov = gov;
                }
                JSONObject o = new JSONObject();
                o.put("dir", p.dir);
                o.put("name", p.name);
                o.put("min", p.min);
                o.put("max", p.max);
                o.put("gov", p.gov);
                origArr.put(o);

                boolean changed = false;
                if (!newGov.equals(p.gov)) {
                    cmds.append("echo ").append(newGov).append(" > ").append(p.dir).append("/scaling_governor; ");
                    explain.append(p.name).append(" 调速器 ").append(p.gov).append("→").append(newGov).append("；");
                    changed = true;
                }
                // 写最大值时先收缩 min 再写 max，避免越界报错
                if (newMax != p.max) {
                    cmds.append("echo ").append(newMax).append(" > ").append(p.dir).append("/scaling_max_freq; ");
                    explain.append(p.name).append(" 上限 ").append(p.max / 1000).append("→").append(newMax / 1000).append("MHz；");
                    changed = true;
                }
                if (newMin != p.min) {
                    if (newMin > p.max && newMax < newMin) cmds.append("echo ").append(newMax).append(" > ").append(p.dir).append("/scaling_max_freq; ");
                    cmds.append("echo ").append(newMin).append(" > ").append(p.dir).append("/scaling_min_freq; ");
                    explain.append(p.name).append(" 下限 ").append(p.min / 1000).append("→").append(newMin / 1000).append("MHz；");
                    changed = true;
                }
                if (!changed) origArr.remove(origArr.length() - 1);
            }
            if (cmds.length() == 0) {
                r.text = "没有实际改动（参数与当前一致，或该簇不支持所选调速器）";
                return r;
            }
            cmds.append("echo DONE");
            Root.R res = Root.su(sh(cmds.toString()), 15000);
            boolean done = res.out != null && res.out.contains("DONE");
            // 记录改动
            JSONObject rec = new JSONObject();
            String id = "c" + UUID.randomUUID().toString().substring(0, 6);
            rec.put("id", id);
            rec.put("t", System.currentTimeMillis());
            rec.put("type", "cpu");
            rec.put("title", "CPU 调频/调速器");
            rec.put("explain", explain.toString());
            rec.put("orig", origArr);
            if (done && origArr.length() > 0) Store.addChange(c, rec);
            r.ok = done;
            r.explain = explain.toString();
            r.text = done ? ("已应用：" + explain + "（改动已记录为 #" + id + "，可一键恢复）" + "\n恢复命令：cpu_restore(record_id=" + id + ")")
                    : "写入失败：" + (res.out == null ? "" : res.out.trim());
            Store.audit(c, "root", "cpu_set " + a + " → " + r.text);
            return r;
        } catch (Throwable t) {
            r.text = "执行失败：" + t;
            return r;
        }
    }

    private static Result restoreOne(Context c, JSONObject a) {
        Result r = new Result();
        String id = a.optString("record_id", "");
        JSONArray arr = Store.changes(c);
        JSONObject rec = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) rec = o;
        }
        if (rec == null) {
            r.text = "找不到改动记录 #" + id;
            return r;
        }
        StringBuilder cmds = new StringBuilder();
        StringBuilder ex = new StringBuilder();
        JSONArray orig = rec.optJSONArray("orig");
        for (int i = 0; orig != null && i < orig.length(); i++) {
            JSONObject o = orig.optJSONObject(i);
            if (o == null) continue;
            String dir = o.optString("dir");
            boolean okDir = false;
            for (String d : POLICY_DIRS) if (d.equals(dir)) okDir = true;
            if (!okDir) continue;
            cmds.append("echo ").append(o.optLong("max")).append(" > ").append(dir).append("/scaling_max_freq; ");
            cmds.append("echo ").append(o.optLong("min")).append(" > ").append(dir).append("/scaling_min_freq; ");
            cmds.append("echo ").append(o.optString("gov")).append(" > ").append(dir).append("/scaling_governor; ");
            ex.append(o.optString("name")).append(" 恢复 ").append(o.optLong("min") / 1000).append("–").append(o.optLong("max") / 1000).append("MHz ").append(o.optString("gov")).append("；");
        }
        if (cmds.length() == 0) {
            r.text = "记录里没有可恢复项";
            return r;
        }
        cmds.append("echo DONE");
        Root.R res = Root.su(sh(cmds.toString()), 15000);
        boolean done = res.out != null && res.out.contains("DONE");
        // 写后回读校验：确认每个 policy 的 min/max/governor 真的回到原值，避免“假恢复”还删掉记录
        String mismatch = "";
        if (done && orig != null) {
            for (int i = 0; i < orig.length(); i++) {
                JSONObject o = orig.optJSONObject(i);
                if (o == null) continue;
                String dir = o.optString("dir");
                boolean okDir = false;
                for (String d : POLICY_DIRS) if (d.equals(dir)) okDir = true;
                if (!okDir) continue;
                String gotMin = readNode(dir + "/scaling_min_freq");
                String gotMax = readNode(dir + "/scaling_max_freq");
                String gotGov = readNode(dir + "/scaling_governor");
                if (gotMin.isEmpty() && gotMax.isEmpty()) {
                    // 读不到节点（临时 Root 掉线 / 节点消失）时不能判定成功
                    done = false;
                    mismatch = o.optString("name") + " 节点读取失败";
                    break;
                }
                if (num(gotMin, -1) != o.optLong("min") || num(gotMax, -1) != o.optLong("max")
                        || !gotGov.equals(o.optString("gov"))) {
                    done = false;
                    mismatch = o.optString("name") + " 回读 " + gotMin + "/" + gotMax + "/" + gotGov
                            + " ≠ 原值 " + o.optLong("min") + "/" + o.optLong("max") + "/" + o.optString("gov");
                    break;
                }
            }
        } else if (!done) {
            String ro = res.out == null ? "" : res.out.trim();
            if (ro.isEmpty()) mismatch = "Root 未就绪或命令超时";
            else mismatch = ro.length() > 120 ? ro.substring(0, 120) : ro;
        }
        if (done) Store.removeChange(c, id);
        r.ok = done;
        r.explain = "恢复 #" + id + "：" + ex;
        if (done) {
            r.text = "已恢复并校验 #" + id + "：" + ex;
        } else {
            r.text = "恢复失败 #" + id + "（记录已保留，可重试）：" + (mismatch.isEmpty() ? "Root 未就绪或写入失败" : mismatch);
        }
        Store.audit(c, "root", "cpu_restore #" + id + " → " + r.text);
        return r;
    }

    private static Result restoreAll(Context c, JSONObject a) {
        Result r = new Result();
        JSONArray arr = Store.changes(c);
        if (arr.length() == 0) {
            r.ok = true;
            r.explain = "全部恢复（0 项）";
            r.text = "没有待恢复的改动";
            return r;
        }
        int n = 0, fail = 0;
        StringBuilder sb = new StringBuilder();
        // 按改动时间倒序恢复（最新改动先回退），最终回到最早一次改动前的原始值
        for (int i = arr.length() - 1; i >= 0; i--) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            JSONObject q = new JSONObject();
            try { q.put("record_id", o.optString("id")); } catch (Exception ignored) {}
            Result one = restoreOne(c, q);
            if (one.ok) n++; else fail++;
            sb.append(one.text).append("\n");
        }
        r.ok = fail == 0 && n > 0;
        r.explain = "全部恢复（" + n + " 项成功" + (fail > 0 ? "，" + fail + " 项失败" : "") + "）";
        if (fail == 0) {
            r.text = "已一键恢复并校验 " + n + " 项：\n" + sb.toString().trim();
        } else {
            r.text = "一键恢复未全部成功：成功 " + n + " 项，失败 " + fail + " 项（失败记录已保留，可重试）\n" + sb.toString().trim();
        }
        Store.audit(c, "root", "cpu_restore_all → " + r.text);
        return r;
    }

    private static Result memDrop(Context c, JSONObject a) {
        Result r = new Result();
        Root.R res = Root.su(sh("sync; echo 3 > /proc/sys/vm/drop_caches; echo DONE"), 15000);
        r.ok = res.out != null && res.out.contains("DONE");
        r.explain = "清理系统缓存（drop_caches，只读类临时操作，无需恢复）";
        r.text = r.ok ? "已清理系统缓存" : "清理失败";
        Store.audit(c, "root", "mem_drop → " + r.text);
        return r;
    }
}