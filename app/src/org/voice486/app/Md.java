package org.voice486.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量 Markdown 渲染器（v0.4.1）：把模型输出排版成可读的工具风消息。
 * 支持：标题、段落、无序/有序列表（含缩进）、代码块、行内代码、粗体/斜体/删除线、引用、
 * 分隔线、链接、简单表格。不使用 WebView，纯原生 View，亮暗主题跟随 Theme。
 */
public class Md {

    public static class MdView extends LinearLayout {
        private String raw = "";

        MdView(Context c) {
            super(c);
            setOrientation(VERTICAL);
        }

        public void setMarkdown(String md) {
            raw = md == null ? "" : md;
            removeAllViews();
            renderInto(getContext(), this, raw, false);
        }

        public String getMarkdown() {
            return raw;
        }
    }

    public static MdView view(Context c, String markdown) {
        MdView v = new MdView(c);
        v.setMarkdown(markdown);
        return v;
    }

    /** 紧凑模式（半窗）：略小字号、更少留白。 */
    public static View compact(Context c, String markdown) {
        LinearLayout col = Theme.col(c);
        renderInto(c, col, markdown == null ? "" : markdown, true);
        return col;
    }

    private static final Pattern RE_HEADING = Pattern.compile("^\\s{0,3}(#{1,4})\\s+(.*?)\\s*#*\\s*$");
    private static final Pattern RE_HR = Pattern.compile("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$");
    private static final Pattern RE_UL = Pattern.compile("^(\\s*)[-*+•]\\s+(.*)$");
    private static final Pattern RE_OL = Pattern.compile("^(\\s*)(\\d{1,2})[.)、]\\s+(.*)$");
    private static final Pattern RE_TABLE_SEP = Pattern.compile("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)+\\|?\\s*$");

    private static void renderInto(Context c, LinearLayout out, String md, boolean compact) {
        String s = md.replace("\r\n", "\n").replace('\r', '\n');
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        String[] lines = s.split("\n", -1);
        int i = 0;
        int n = lines.length;
        float baseSp = compact ? 14f : 15f;
        int textCol = Theme.TXT;

        while (i < n) {
            String line = lines[i];
            String tr = line.trim();
            if (tr.isEmpty()) {
                i++;
                continue;
            }

            // ---- 代码块 ----
            if (tr.startsWith("```")) {
                String lang = tr.substring(3).trim();
                StringBuilder code = new StringBuilder();
                i++;
                while (i < n && !lines[i].trim().startsWith("```")) {
                    if (code.length() > 0) code.append('\n');
                    code.append(lines[i]);
                    i++;
                }
                if (i < n) i++; // 跳过结束围栏
                out.addView(codeBlock(c, lang, code.toString(), compact));
                continue;
            }

            // ---- 表格 ----
            if (tr.contains("|") && i + 1 < n && RE_TABLE_SEP.matcher(lines[i + 1]).matches()) {
                List<String[]> rows = new ArrayList<>();
                rows.add(splitRow(line));
                i += 2;
                while (i < n) {
                    String tl = lines[i].trim();
                    if (tl.isEmpty() || !tl.contains("|")) break;
                    if (tl.startsWith("```")) break;
                    rows.add(splitRow(lines[i]));
                    i++;
                }
                out.addView(table(c, rows, compact));
                continue;
            }

            // ---- 分隔线 ----
            if (RE_HR.matcher(line).matches()) {
                View d = new View(c);
                d.setBackgroundColor(Theme.DIVIDER);
                LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Theme.dpi(c, 1)));
                dp.topMargin = Theme.dpi(c, 8);
                dp.bottomMargin = Theme.dpi(c, 8);
                out.addView(d, dp);
                i++;
                continue;
            }

            // ---- 标题 ----
            Matcher hm = RE_HEADING.matcher(line);
            if (hm.find()) {
                int level = hm.group(1).length();
                String txt = hm.group(2).trim();
                if (!txt.isEmpty()) {
                    TextView tv = Theme.tvBold(c, "", 0, textCol);
                    tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,
                            compact ? 13.5f + (4 - level) * 0.8f : 13.8f + (4 - level) * 1.1f);
                    tv.setLineSpacing(Theme.dp(c, 2), 1f);
                    tv.setText(inline(c, txt, true));
                    LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    hp.topMargin = Theme.dpi(c, level <= 2 ? 8 : 5);
                    hp.bottomMargin = Theme.dpi(c, 3);
                    out.addView(tv, hp);
                }
                i++;
                continue;
            }

            // ---- 引用 ----
            if (tr.startsWith(">")) {
                StringBuilder q = new StringBuilder();
                while (i < n && lines[i].trim().startsWith(">")) {
                    String ql = lines[i].trim().substring(1).trim();
                    if (q.length() > 0) q.append('\n');
                    q.append(ql);
                    i++;
                }
                LinearLayout row = Theme.row(c);
                row.setBackground(Theme.roundStroke(Theme.alpha(Theme.ACCENT, 0.06f), 0, 0, Theme.dp(c, 8)));
                View bar = new View(c);
                bar.setBackground(Theme.roundStroke(Theme.ACCENT, 0, 0, Theme.dp(c, 2)));
                row.addView(bar, new LinearLayout.LayoutParams(Theme.dpi(c, 3), ViewGroup.LayoutParams.MATCH_PARENT));
                TextView tv = Theme.tv(c, "", baseSp - 0.5f, Theme.TXT_DIM);
                tv.setLineSpacing(Theme.dp(c, 2.5f), 1f);
                tv.setPadding(Theme.dpi(c, 10), Theme.dpi(c, 7), Theme.dpi(c, 10), Theme.dpi(c, 7));
                tv.setText(inline(c, q.toString(), false));
                row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                qp.topMargin = Theme.dpi(c, 5);
                qp.bottomMargin = Theme.dpi(c, 5);
                out.addView(row, qp);
                continue;
            }

            // ---- 列表（连续项合并为一组） ----
            Matcher ul = RE_UL.matcher(line);
            Matcher ol = RE_OL.matcher(line);
            if (ul.matches() || ol.matches()) {
                LinearLayout listCol = Theme.col(c);
                boolean any = false;
                while (i < n) {
                    String l = lines[i];
                    Matcher mu = RE_UL.matcher(l);
                    Matcher mo = RE_OL.matcher(l);
                    if (mu.matches()) {
                        int lvl = Math.min(3, indentLevel(mu.group(1)));
                        addListItem(c, listCol, "\u2022", lvl, mu.group(2), baseSp, compact);
                        any = true;
                        i++;
                    } else if (mo.matches()) {
                        int lvl = Math.min(3, indentLevel(mo.group(1)));
                        addListItem(c, listCol, mo.group(2) + ".", lvl, mo.group(3), baseSp, compact);
                        any = true;
                        i++;
                    } else {
                        break;
                    }
                }
                if (any) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.topMargin = Theme.dpi(c, 4);
                    lp.bottomMargin = Theme.dpi(c, 2);
                    out.addView(listCol, lp);
                }
                continue;
            }

            // ---- 段落（收集到空行或下一个块级语法） ----
            StringBuilder para = new StringBuilder();
            while (i < n) {
                String l = lines[i];
                String tl = l.trim();
                if (tl.isEmpty()) break;
                if (para.length() > 0) {
                    if (tl.startsWith("```") || tl.startsWith(">") || RE_HEADING.matcher(l).find()
                            || RE_HR.matcher(l).matches() || RE_UL.matcher(l).matches() || RE_OL.matcher(l).matches()) break;
                    if (tl.contains("|") && i + 1 < n && RE_TABLE_SEP.matcher(lines[i + 1]).matches()) break;
                    para.append('\n');
                }
                para.append(stripInlineHtml(l));
                i++;
            }
            if (para.length() > 0) {
                TextView tv = Theme.tv(c, "", baseSp, textCol);
                tv.setLineSpacing(Theme.dp(c, compact ? 2f : 3f), 1f);
                CharSequence cs = inline(c, para.toString(), false);
                tv.setText(cs);
                boolean hasLink = cs instanceof Spanned && ((Spanned) cs).getSpans(0, cs.length(), ClickableSpan.class).length > 0;
                if (hasLink) {
                    tv.setMovementMethod(LinkMovementMethod.getInstance());
                    tv.setHighlightColor(Color.TRANSPARENT);
                } else {
                    tv.setTextIsSelectable(true);
                }
                LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pp.topMargin = Theme.dpi(c, 3);
                pp.bottomMargin = Theme.dpi(c, 3);
                out.addView(tv, pp);
            }
        }
    }

    private static int indentLevel(String ws) {
        if (ws == null || ws.isEmpty()) return 0;
        int spaces = 0;
        for (int i = 0; i < ws.length(); i++) {
            char ch = ws.charAt(i);
            if (ch == '\t') spaces += 4;
            else if (ch == '\u3000') spaces += 2;
            else spaces += 1;
        }
        if (spaces >= 8) return 3;
        if (spaces >= 6) return 2;
        if (spaces >= 2) return 1;
        return 0;
    }

    private static void addListItem(Context c, LinearLayout col, String marker, int lvl, String content, float sp, boolean compact) {
        LinearLayout row = Theme.row(c);
        row.setGravity(Gravity.TOP);
        int left = Theme.dpi(c, 4 + lvl * 16);
        row.setPadding(left, Theme.dpi(c, compact ? 1 : 2), 0, Theme.dpi(c, compact ? 1 : 2));
        TextView mk = Theme.tvBold(c, marker, sp - 0.5f, Theme.ACCENT2);
        mk.setGravity(Gravity.END);
        mk.setTypeface(Theme.MONO);
        row.addView(mk, new LinearLayout.LayoutParams(Theme.dpi(c, 22), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(Theme.hspace(c, 7));
        TextView tv = Theme.tv(c, "", sp - (lvl > 0 ? 0.5f : 0), Theme.TXT);
        tv.setLineSpacing(Theme.dp(c, compact ? 2f : 3f), 1f);
        tv.setText(inline(c, content, false));
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(row);
    }

    private static View codeBlock(Context c, String lang, String code, boolean compact) {
        LinearLayout box = Theme.col(c);
        box.setBackground(Theme.roundStroke(Theme.INSET, Theme.BORDER_SOFT, Theme.dpi(c, 1), Theme.dp(c, 10)));
        box.setPadding(Theme.dpi(c, 10), Theme.dpi(c, 8), Theme.dpi(c, 10), Theme.dpi(c, 8));
        if (lang != null && !lang.isEmpty()) {
            TextView lg = Theme.mono(c, lang.toLowerCase(), 9.5f, Theme.TXT_FAINT);
            lg.setPadding(0, 0, 0, Theme.dpi(c, 4));
            box.addView(lg);
        }
        TextView tv = Theme.mono(c, code, compact ? 11f : 12f, Theme.TXT);
        tv.setLineSpacing(Theme.dp(c, 2), 1f);
        tv.setTextIsSelectable(true);
        HorizontalScrollView hsv = new HorizontalScrollView(c);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.addView(tv, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(hsv);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dpi(c, 5);
        lp.bottomMargin = Theme.dpi(c, 5);
        box.setLayoutParams(lp);
        return box;
    }

    private static String[] splitRow(String line) {
        String t = line.trim();
        if (t.startsWith("|")) t = t.substring(1);
        if (t.endsWith("|")) t = t.substring(0, t.length() - 1);
        String[] raw = t.split("\\|", -1);
        for (int i = 0; i < raw.length; i++) raw[i] = raw[i].trim();
        return raw;
    }

    private static View table(Context c, List<String[]> rows, boolean compact) {
        LinearLayout box = Theme.col(c);
        box.setBackground(Theme.roundStroke(Theme.INSET, Theme.BORDER_SOFT, Theme.dpi(c, 1), Theme.dp(c, 10)));
        box.setClipToOutline(true);
        int cols = 0;
        for (String[] r : rows) cols = Math.max(cols, r.length);
        if (cols <= 0) cols = 1;
        float sp = cols >= 4 ? 11f : 12.5f;
        for (int ri = 0; ri < rows.size(); ri++) {
            String[] r = rows.get(ri);
            LinearLayout row = Theme.row(c);
            row.setBackgroundColor(ri == 0 ? Theme.SURFACE2 : (ri % 2 == 0 ? Theme.alpha(Theme.TXT, 0.025f) : 0));
            for (int ci = 0; ci < cols; ci++) {
                String cell = ci < r.length ? r[ci] : "";
                TextView tv = ri == 0 ? Theme.tvBold(c, "", sp, Theme.TXT) : Theme.tv(c, "", sp, Theme.TXT);
                tv.setLineSpacing(Theme.dp(c, 1.5f), 1f);
                tv.setPadding(Theme.dpi(c, 7), Theme.dpi(c, 6), Theme.dpi(c, 7), Theme.dpi(c, 6));
                tv.setText(inline(c, cell, ri == 0));
                row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (ci < cols - 1) {
                    View v = new View(c);
                    v.setBackgroundColor(Theme.BORDER_SOFT);
                    row.addView(v, new LinearLayout.LayoutParams(Math.max(1, Theme.dpi(c, 1)), ViewGroup.LayoutParams.MATCH_PARENT));
                }
            }
            box.addView(row);
            if (ri < rows.size() - 1) {
                View h = new View(c);
                h.setBackgroundColor(Theme.BORDER_SOFT);
                box.addView(h, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Theme.dpi(c, 1))));
            }
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dpi(c, 6);
        lp.bottomMargin = Theme.dpi(c, 6);
        box.setLayoutParams(lp);
        return box;
    }

    private static String stripInlineHtml(String s) {
        return s.replaceAll("<br\\s*/?>", "").replaceAll("</?(b|strong|i|em|code|span)[^>]*>", "");
    }

    // ---------------- 行内格式 ----------------
    public static CharSequence inline(Context c, String s, boolean baseBold) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int i = 0, n = s.length();
        while (i < n) {
            char ch = s.charAt(i);

            // 反斜杠转义
            if (ch == '\\' && i + 1 < n && "\\`*_{}[]()#+-.!~|>".indexOf(s.charAt(i + 1)) >= 0) {
                sb.append(s.charAt(i + 1));
                i += 2;
                continue;
            }

            // 行内代码
            if (ch == '`') {
                int e = s.indexOf('`', i + 1);
                if (e > i + 1) {
                    int st = sb.length();
                    String code = s.substring(i + 1, e);
                    sb.append(code);
                    int en = sb.length();
                    sb.setSpan(new TypefaceSpan("monospace"), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new ForegroundColorSpan(Theme.ACCENT2), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new BackgroundColorSpan(Theme.alpha(Theme.ACCENT, 0.10f)), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new RelativeSizeSpan(0.92f), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = e + 1;
                    continue;
                }
            }

            // 图片 ![alt](url) -> alt
            if (ch == '!' && i + 1 < n && s.charAt(i + 1) == '[') {
                int rb = s.indexOf(']', i + 2);
                if (rb > 0 && rb + 1 < n && s.charAt(rb + 1) == '(') {
                    int rp = s.indexOf(')', rb + 2);
                    if (rp > 0) {
                        sb.append(s, i + 2, rb);
                        i = rp + 1;
                        continue;
                    }
                }
            }

            // 链接 [text](url)
            if (ch == '[') {
                int rb = s.indexOf(']', i + 1);
                if (rb > 0 && rb + 1 < n && s.charAt(rb + 1) == '(') {
                    int rp = s.indexOf(')', rb + 2);
                    if (rp > 0) {
                        String label = s.substring(i + 1, rb);
                        final String url = s.substring(rb + 2, rp).trim();
                        int st = sb.length();
                        sb.append(label.isEmpty() ? url : label);
                        int en = sb.length();
                        sb.setSpan(new ForegroundColorSpan(Theme.ACCENT), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        sb.setSpan(new UnderlineSpan(), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        sb.setSpan(new ClickableSpan() {
                            @Override public void onClick(View w) {
                                try {
                                    w.getContext().startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)));
                                } catch (Throwable ignored) {
                                }
                            }
                            @Override public void updateDrawState(TextPaint ds) {
                                ds.setColor(Theme.ACCENT);
                                ds.setUnderlineText(true);
                            }
                        }, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        i = rp + 1;
                        continue;
                    }
                }
            }

            // 粗体 ** / __
            if ((ch == '*' || ch == '_') && i + 1 < n && s.charAt(i + 1) == ch) {
                String mark = s.substring(i, i + 2);
                int e = s.indexOf(mark, i + 2);
                if (e > i + 2) {
                    String inner = s.substring(i + 2, e);
                    int st = sb.length();
                    sb.append(inline(c, inner, true));
                    int en = sb.length();
                    sb.setSpan(new StyleSpan(Typeface.BOLD), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = e + 2;
                    continue;
                }
            }

            // 删除线 ~~
            if (ch == '~' && i + 1 < n && s.charAt(i + 1) == '~') {
                int e = s.indexOf("~~", i + 2);
                if (e > i + 2) {
                    int st = sb.length();
                    sb.append(inline(c, s.substring(i + 2, e), baseBold));
                    int en = sb.length();
                    sb.setSpan(new StrikethroughSpan(), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = e + 2;
                    continue;
                }
            }

            // 斜体 * / _
            if (ch == '*' || ch == '_') {
                int e = s.indexOf(ch, i + 1);
                if (e > i + 1 && s.charAt(i + 1) != ' ' && s.charAt(e - 1) != ' ') {
                    String inner = s.substring(i + 1, e);
                    if (inner.indexOf(' ') < 0 || ch == '*') {
                        int st = sb.length();
                        sb.append(inline(c, inner, baseBold));
                        int en = sb.length();
                        sb.setSpan(new StyleSpan(Typeface.ITALIC), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        i = e + 1;
                        continue;
                    }
                }
            }

            if (ch == '\n') {
                sb.append('\n');
                i++;
                continue;
            }
            sb.append(ch);
            i++;
        }
        return sb;
    }

    // ---------------- 纯文本（半窗 / 摘要用） ----------------
    public static String plain(String md) {
        if (md == null) return "";
        String s = md.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder out = new StringBuilder();
        String[] lines = s.split("\n", -1);
        boolean inCode = false;
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("```")) {
                inCode = !inCode;
                continue;
            }
            if (inCode) {
                out.append(line).append('\n');
                continue;
            }
            if (RE_HR.matcher(line).matches()) {
                out.append("——\n");
                continue;
            }
            Matcher hm = RE_HEADING.matcher(line);
            if (hm.find()) {
                out.append(hm.group(2).trim()).append('\n');
                continue;
            }
            if (t.startsWith(">")) {
                out.append(t.substring(1).trim()).append('\n');
                continue;
            }
            Matcher ul = RE_UL.matcher(line);
            if (ul.matches()) {
                out.append("• ").append(ul.group(2).trim()).append('\n');
                continue;
            }
            Matcher ol = RE_OL.matcher(line);
            if (ol.matches()) {
                out.append(ol.group(2)).append(". ").append(ol.group(3).trim()).append('\n');
                continue;
            }
            if (t.contains("|") && !t.matches("^[:|\\-\\s]+$")) {
                String[] cells = splitRow(line);
                StringBuilder r = new StringBuilder();
                for (int i = 0; i < cells.length; i++) {
                    if (i > 0) r.append(" · ");
                    r.append(stripInline(cells[i]));
                }
                out.append(r).append('\n');
                continue;
            }
            out.append(line).append('\n');
        }
        String res = out.toString().replaceAll("\\n{3,}", "\n\n").trim();
        return stripInline(res);
    }

    private static String stripInline(String s) {
        if (s == null) return "";
        String r = s;
        r = r.replaceAll("!\\[([^\\]]*)\\]\\([^)]*\\)", "$1");
        r = r.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1");
        r = r.replaceAll("`([^`]+)`", "$1");
        r = r.replaceAll("\\*\\*([^*]+)\\*\\*", "$1");
        r = r.replaceAll("__([^_]+)__", "$1");
        r = r.replaceAll("~~([^~]+)~~", "$1");
        r = r.replaceAll("(?<!\\*)\\*([^*\\n]+)\\*(?!\\*)", "$1");
        r = r.replaceAll("</?(b|strong|i|em|code|span)[^>]*>", "");
        return r;
    }
}