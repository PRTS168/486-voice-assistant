package org.voice486.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 486 v0.4 设计系统：工具感 / 无表情符号 / 跟随系统亮暗模式。
 * 调色板为非 final 静态字段：Activity 重建时 Theme.apply(context) 按系统 uiMode 切换深/浅两套色板，
 * 之后新建的所有 View 直接引用 Theme.XXX 即自动取到当前色板。
 */
public final class Theme {
    private Theme() {}

    public static boolean IS_NIGHT = true;

    // ---- 深色调色板（石墨黑，v0.3 基线） ----
    private static final int D_BG0 = 0xFF0B0C0F;
    private static final int D_BG1 = 0xFF101216;
    private static final int D_SURFACE = 0xFF14161B;
    private static final int D_SURFACE2 = 0xFF1A1D24;
    private static final int D_SURFACE3 = 0xFF20242D;
    private static final int D_SHEET = 0xFF111318;
    private static final int D_INSET = 0xFF0F1115;
    private static final int D_INSET2 = 0xFF0C0E12;
    private static final int D_BORDER = 0xFF262A33;
    private static final int D_BORDER_SOFT = 0xFF1C2027;
    private static final int D_DIVIDER = 0x14FFFFFF;
    private static final int D_TXT = 0xFFF2F4F7;
    private static final int D_TXT_DIM = 0xFF9AA2B1;
    private static final int D_TXT_FAINT = 0xFF687080;
    private static final int D_ACCENT = 0xFF4C8DFF;
    private static final int D_ACCENT_PRESS = 0xFF3B76E0;
    private static final int D_ACCENT2 = 0xFF34D399;
    private static final int D_WARN = 0xFFF59E0B;
    private static final int D_DANGER = 0xFFF87171;
    private static final int D_T0 = 0xFF34D399;
    private static final int D_T1 = 0xFF60A5FA;
    private static final int D_T2 = 0xFFF59E0B;
    private static final int D_T3 = 0xFFF87171;
    private static final int D_SCRIM = 0xCC000000;
    private static final int D_USER_BUBBLE = 0xFF2B62D9;
    private static final int D_GLOW_TOP = 0xFF141923;
    private static final int D_GLOW_BLUE = 0x1F4C8DFF;
    private static final int D_SWITCH_OFF = 0xFF7A8291;
    private static final int D_TRACK_OFF = 0xFF2A2E37;

    // ---- 浅色调色板（冷灰白 + 深一档强调色，保证对比度） ----
    private static final int L_BG0 = 0xFFF3F4F7;
    private static final int L_BG1 = 0xFFEBEEF3;
    private static final int L_SURFACE = 0xFFFFFFFF;
    private static final int L_SURFACE2 = 0xFFF1F3F7;
    private static final int L_SURFACE3 = 0xFFE7EBF1;
    private static final int L_SHEET = 0xFFFFFFFF;
    private static final int L_INSET = 0xFFF2F4F8;
    private static final int L_INSET2 = 0xFFE9ECF2;
    private static final int L_BORDER = 0xFFD7DCE5;
    private static final int L_BORDER_SOFT = 0xFFE5E9F0;
    private static final int L_DIVIDER = 0x12000000;
    private static final int L_TXT = 0xFF11151C;
    private static final int L_TXT_DIM = 0xFF576170;
    private static final int L_TXT_FAINT = 0xFF8A94A4;
    private static final int L_ACCENT = 0xFF2563EB;
    private static final int L_ACCENT_PRESS = 0xFF1D4FD7;
    private static final int L_ACCENT2 = 0xFF0E9F6E;
    private static final int L_WARN = 0xFFB86A05;
    private static final int L_DANGER = 0xFFD92D2D;
    private static final int L_T0 = 0xFF0E9F6E;
    private static final int L_T1 = 0xFF2563EB;
    private static final int L_T2 = 0xFFB86A05;
    private static final int L_T3 = 0xFFD92D2D;
    private static final int L_SCRIM = 0x66000000;
    private static final int L_USER_BUBBLE = 0xFF2563EB;
    private static final int L_GLOW_TOP = 0xFFE8EDF6;
    private static final int L_GLOW_BLUE = 0x142563EB;
    private static final int L_SWITCH_OFF = 0xFFB4BCC9;
    private static final int L_TRACK_OFF = 0xFFD5DAE3;

    // ---- 当前色板（由 apply 填充；默认深色） ----
    public static int BG0 = D_BG0, BG1 = D_BG1;
    public static int SURFACE = D_SURFACE, SURFACE2 = D_SURFACE2, SURFACE3 = D_SURFACE3;
    public static int SHEET = D_SHEET, INSET = D_INSET, INSET2 = D_INSET2;
    public static int BORDER = D_BORDER, BORDER_SOFT = D_BORDER_SOFT, DIVIDER = D_DIVIDER;
    public static int TXT = D_TXT, TXT_DIM = D_TXT_DIM, TXT_FAINT = D_TXT_FAINT;
    public static int ACCENT = D_ACCENT, ACCENT_PRESS = D_ACCENT_PRESS, ACCENT2 = D_ACCENT2;
    public static int WARN = D_WARN, DANGER = D_DANGER;
    public static int T0 = D_T0, T1 = D_T1, T2 = D_T2, T3 = D_T3;
    public static int SCRIM = D_SCRIM, USER_BUBBLE = D_USER_BUBBLE;
    public static int GLOW_TOP = D_GLOW_TOP, GLOW_BLUE = D_GLOW_BLUE;
    public static int SWITCH_OFF = D_SWITCH_OFF, TRACK_OFF = D_TRACK_OFF;

    /** 按系统亮暗模式刷新当前色板（Activity/Service/Overlay 创建 UI 前调用）。 */
    public static void apply(Context c) {
        if (c == null) return;
        boolean night = true;
        try {
            int mode = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            night = mode != Configuration.UI_MODE_NIGHT_NO;
        } catch (Exception ignored) {
        }
        IS_NIGHT = night;
        if (night) {
            BG0 = D_BG0; BG1 = D_BG1; SURFACE = D_SURFACE; SURFACE2 = D_SURFACE2; SURFACE3 = D_SURFACE3;
            SHEET = D_SHEET; INSET = D_INSET; INSET2 = D_INSET2;
            BORDER = D_BORDER; BORDER_SOFT = D_BORDER_SOFT; DIVIDER = D_DIVIDER;
            TXT = D_TXT; TXT_DIM = D_TXT_DIM; TXT_FAINT = D_TXT_FAINT;
            ACCENT = D_ACCENT; ACCENT_PRESS = D_ACCENT_PRESS; ACCENT2 = D_ACCENT2;
            WARN = D_WARN; DANGER = D_DANGER;
            T0 = D_T0; T1 = D_T1; T2 = D_T2; T3 = D_T3;
            SCRIM = D_SCRIM; USER_BUBBLE = D_USER_BUBBLE;
            GLOW_TOP = D_GLOW_TOP; GLOW_BLUE = D_GLOW_BLUE;
            SWITCH_OFF = D_SWITCH_OFF; TRACK_OFF = D_TRACK_OFF;
        } else {
            BG0 = L_BG0; BG1 = L_BG1; SURFACE = L_SURFACE; SURFACE2 = L_SURFACE2; SURFACE3 = L_SURFACE3;
            SHEET = L_SHEET; INSET = L_INSET; INSET2 = L_INSET2;
            BORDER = L_BORDER; BORDER_SOFT = L_BORDER_SOFT; DIVIDER = L_DIVIDER;
            TXT = L_TXT; TXT_DIM = L_TXT_DIM; TXT_FAINT = L_TXT_FAINT;
            ACCENT = L_ACCENT; ACCENT_PRESS = L_ACCENT_PRESS; ACCENT2 = L_ACCENT2;
            WARN = L_WARN; DANGER = L_DANGER;
            T0 = L_T0; T1 = L_T1; T2 = L_T2; T3 = L_T3;
            SCRIM = L_SCRIM; USER_BUBBLE = L_USER_BUBBLE;
            GLOW_TOP = L_GLOW_TOP; GLOW_BLUE = L_GLOW_BLUE;
            SWITCH_OFF = L_SWITCH_OFF; TRACK_OFF = L_TRACK_OFF;
        }
    }

    /** 设置状态栏/导航栏明暗图标与底色（浅色模式用深色图标）。 */
    @SuppressWarnings("deprecation")
    public static void styleWindow(Activity a) {
        apply(a);
        try {
            Window w = a.getWindow();
            // 半窗使用 Translucent 主题时系统会带 FLAG_TRANSLUCENT_STATUS，导致 setStatusBarColor 被忽略并显示黑条；这里清掉并显式着色
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
            w.setStatusBarColor(BG0);
            w.setNavigationBarColor(BG0);
            View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility();
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if (!IS_NIGHT) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        } catch (Exception ignored) {
        }
    }

    public static int dialogTheme() {
        return IS_NIGHT ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    /** 统一对话框外观：覆盖 ROM 自带的壁纸取色（会出现棕黄底），改用应用 SURFACE 圆角卡片 + 主题文字色。 */
    public static void styleDialog(android.app.AlertDialog d, android.content.Context c) {
        if (d == null || c == null) return;
        try {
            android.view.Window w = d.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(roundStroke(SURFACE, BORDER, dpi(c, 1), dp(c, 20)));
                w.setDimAmount(IS_NIGHT ? 0.62f : 0.36f);
            }
        } catch (Throwable ignored) {
        }
        try {
            android.view.View root = d.getWindow() == null ? null : d.getWindow().getDecorView();
            if (root != null) tintDialogViews(root);
            android.widget.Button p = d.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
            if (p != null) { p.setTextColor(ACCENT); p.setTypeface(MED); }
            android.widget.Button n = d.getButton(android.app.AlertDialog.BUTTON_NEGATIVE);
            if (n != null) n.setTextColor(TXT_DIM);
            android.widget.Button neu = d.getButton(android.app.AlertDialog.BUTTON_NEUTRAL);
            if (neu != null) neu.setTextColor(TXT_DIM);
        } catch (Throwable ignored) {
        }
    }

    private static void tintDialogViews(android.view.View v) {
        if (v instanceof android.widget.Button) return;
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            if (v.getId() == android.R.id.message) tv.setTextColor(TXT_DIM);
            else { tv.setTextColor(TXT); if (tv.getTypeface() != null && tv.getTypeface().isBold()) tv.setTypeface(MED); }
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) tintDialogViews(g.getChildAt(i));
        }
    }

    /** 权限三档（0 基础 / 1 敏感 / 2 Root）对应颜色。 */
    public static int levelColor(int level) {
        if (level <= 0) return T0;
        if (level == 1) return T2;
        return T3;
    }

    public static String levelName(int level) {
        if (level <= 0) return "基础";
        if (level == 1) return "敏感";
        return "Root";
    }

    /** 内部 tier（0–3）映射到合并后的三档配色。 */
    public static int tierColor(int tier) {
        if (tier <= 1) return T0;
        if (tier == 2) return T2;
        return T3;
    }

    public static String tierName(int tier) {
        if (tier <= 1) return "基础";
        if (tier == 2) return "敏感";
        return "Root";
    }

    public static float dp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }
    public static int dpi(Context c, int v) { return Math.round(dp(c, v)); }

    public static int alpha(int color, float a) {
        return (color & 0x00FFFFFF) | ((int) (Math.max(0, Math.min(1, a)) * 255) << 24);
    }
    public static int mix(int c1, int c2, float t) {
        float u = 1 - t;
        return Color.argb(255,
                (int) (Color.red(c1) * u + Color.red(c2) * t),
                (int) (Color.green(c1) * u + Color.green(c2) * t),
                (int) (Color.blue(c1) * u + Color.blue(c2) * t));
    }

    // ---- 旧字段兼容 ----
    public static final Typeface MONO = Typeface.MONOSPACE;
    public static final Typeface MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    // ---- 背景 / 容器 ----
    public static Drawable surface(Context c, int radiusDp) {
        return roundStroke(SURFACE, BORDER, dpi(c, 1), dp(c, radiusDp));
    }

    public static Drawable surface2(Context c, int radiusDp) {
        return roundStroke(SURFACE2, BORDER, dpi(c, 1), dp(c, radiusDp));
    }

    public static Drawable glass(Context c, int radiusDp) {
        return roundStroke(SURFACE, BORDER, dpi(c, 1), dp(c, radiusDp));
    }

    public static Drawable glassStrong(Context c, int radiusDp) {
        return roundStroke(SURFACE3, BORDER, dpi(c, 1), dp(c, radiusDp));
    }

    public static Drawable sheet(Context c, int radiusDp) {
        GradientDrawable base = new GradientDrawable();
        base.setCornerRadius(dp(c, radiusDp));
        base.setColor(SHEET);
        base.setStroke(dpi(c, 1), BORDER);
        return base;
    }

    public static Drawable grad(Context c, int radiusDp, int colorA, int colorB) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{colorA, colorB});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static Drawable circle(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    public static Drawable strokeCircle(int fill, int strokeColor, int strokePx) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        g.setStroke(strokePx, strokeColor);
        return g;
    }

    public static GradientDrawable roundStroke(int fill, int strokeColor, int strokePx, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(radiusPx);
        g.setColor(fill);
        if (strokePx > 0) g.setStroke(strokePx, strokeColor);
        return g;
    }

    // ---- 文本 ----
    public static TextView tv(Context c, String text, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    public static TextView tvBold(Context c, String text, float sp, int color) {
        TextView t = tv(c, text, sp, color);
        t.setTypeface(MED);
        return t;
    }

    public static TextView mono(Context c, String text, float sp, int color) {
        TextView t = tv(c, text, sp, color);
        t.setTypeface(MONO);
        return t;
    }

    /** 小号标签（卡片内小节标题 / 字段名） */
    public static TextView label(Context c, String text) {
        TextView t = tvBold(c, text, 11.5f, TXT_DIM);
        t.setLetterSpacing(0.04f);
        return t;
    }

    /** 圆角矩形小标签：极浅底色 + 同色文字 */
    public static TextView tag(Context c, String text, int color) {
        TextView t = tvBold(c, text, 10.5f, color);
        t.setPadding(dpi(c, 7), dpi(c, 3), dpi(c, 7), dpi(c, 3));
        t.setBackground(roundStroke(alpha(color, IS_NIGHT ? 0.12f : 0.10f), alpha(color, 0.30f), dpi(c, 1), dp(c, 6)));
        return t;
    }

    public static TextView chip(Context c, String text, int color) {
        return tag(c, text, color);
    }

    /** 主按钮：实心强调色，高度 44dp，圆角 10dp */
    public static TextView button(Context c, String text, int color, View.OnClickListener onClick) {
        TextView b = tvBold(c, text, 14, Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dpi(c, 14), 0, dpi(c, 14), 0);
        b.setMinHeight(dpi(c, 44));
        b.setBackground(roundStroke(color, 0x00000000, 0, dp(c, 10)));
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(onClick);
        pressAnim(b);
        return b;
    }

    /** 次级按钮：卡片底 + 细描边 */
    public static TextView ghostButton(Context c, String text, int color, View.OnClickListener onClick) {
        TextView b = tvBold(c, text, 14, color);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dpi(c, 14), 0, dpi(c, 14), 0);
        b.setMinHeight(dpi(c, 44));
        b.setBackground(roundStroke(SURFACE2, BORDER, dpi(c, 1), dp(c, 10)));
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(onClick);
        pressAnim(b);
        return b;
    }

    /** 文字按钮：无底色，仅文字 */
    public static TextView textButton(Context c, String text, int color, View.OnClickListener onClick) {
        TextView b = tvBold(c, text, 13, color);
        b.setPadding(dpi(c, 8), dpi(c, 8), dpi(c, 8), dpi(c, 8));
        b.setClickable(true);
        b.setOnClickListener(onClick);
        pressAnim(b);
        return b;
    }

    /** 图标方形按钮（40dp） */
    public static View iconButton(Context c, int icon, int color, View.OnClickListener onClick) {
        android.widget.FrameLayout f = new android.widget.FrameLayout(c);
        f.setBackground(roundStroke(SURFACE, BORDER, dpi(c, 1), dp(c, 10)));
        f.setClickable(true);
        f.setFocusable(true);
        f.setOnClickListener(onClick);
        View iv = Icons.view(c, icon, 20, color);
        android.widget.FrameLayout.LayoutParams p = new android.widget.FrameLayout.LayoutParams(dpi(c, 20), dpi(c, 20));
        p.gravity = Gravity.CENTER;
        f.addView(iv, p);
        f.setContentDescription("");
        pressAnim(f);
        return f;
    }

    public static void pressAnim(View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start();
                    view.setAlpha(0.86f);
                } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f).setDuration(150).start();
                    view.setAlpha(1f);
                }
                return false;
            }
        });
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }
    public static LinearLayout.LayoutParams lpW(int w, float weight) {
        return new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    public static View space(Context c, int dp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dpi(c, dp)));
        return v;
    }

    public static View hspace(Context c, int dp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dpi(c, dp), 1));
        return v;
    }

    public static View flex() {
        View v = new View(null);
        return v;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dpi(c, 1)));
        v.setLayoutParams(p);
        return v;
    }

    public static void fadeIn(View v, int delay) {
        v.setAlpha(0f);
        v.animate().alpha(1f).setStartDelay(delay).setDuration(180).start();
    }

    /**
     * 静态背景：底色 + 顶部极淡冷光（亮暗两套），不重绘、不耗电。
     */
    public static class BackgroundView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        public BackgroundView(Context c) {
            super(c);
            Theme.apply(c);
            setBackgroundColor(BG0);
        }

        public void setAnimate(boolean a) { /* 静默背景，保留接口兼容 */ }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            cv.drawColor(BG0);
            float topH = Math.min(h * 0.34f, dp(getContext(), 300));
            p.setShader(new LinearGradient(0, 0, 0, topH, GLOW_TOP, BG0, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, topH, p);
            p.setShader(new RadialGradient(w * 0.88f, -topH * 0.15f, topH * 1.15f,
                    new int[]{GLOW_BLUE, alpha(GLOW_BLUE, 0f)}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, topH, p);
            p.setShader(null);
        }
    }

    /** 兼容旧引用 */
    public static class AuroraView extends BackgroundView {
        public AuroraView(Context c) { super(c); }
    }

    public static String ellipsize(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}