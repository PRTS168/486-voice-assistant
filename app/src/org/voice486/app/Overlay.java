package org.voice486.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * 工作模式任务运行期间的置顶悬浮球（两个，任何时候不能隐藏）：
 *  - 任务球：深底细描边 + 单色旋转弧，表示任务运行中
 *  - 强停球：深底红描边 + 中央停止方块，按住 0.5 秒强制终止
 * 任务结束立即全部移除；待命时不显示任何悬浮元素。v0.3 极简单色风格，无表情符号。
 */
public class Overlay {
    private static Overlay INST;
    private final Context app;
    private final WindowManager wm;
    private View taskBall, stopBall;
    private boolean shown = false;
    private Runnable onStop;
    private ValueAnimator pulse;

    private Overlay(Context c) {
        app = c.getApplicationContext();
        wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
    }

    public static synchronized Overlay get(Context c) {
        if (INST == null) INST = new Overlay(c);
        return INST;
    }

    public static synchronized boolean hasOverlayPermission(Context c) {
        return Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(c);
    }

    public boolean isShown() {
        return shown;
    }

    public void show(String label, Runnable onStop) {
        if (shown) {
            this.onStop = onStop;
            return;
        }
        this.onStop = onStop;
        try {
            Theme.apply(app);
            taskBall = new TaskBallView(app, label, this::openMainFull);
            stopBall = new StopBallView(app, this::fireStop);
            int y = Theme.dpi(app, 214);
            wm.addView(taskBall, lp(Gravity.TOP | Gravity.END, y, 8));
            wm.addView(stopBall, lp(Gravity.TOP | Gravity.END, y + Theme.dpi(app, 70), 8));
            shown = true;
        } catch (Throwable t) {
            shown = false;
        }
    }

    /** 点击 486 进度球：把主界面带回前台并回到全屏会话（任务不中断）。 */
    private void openMainFull() {
        try {
            android.content.Intent i = new android.content.Intent(app, MainActivity.class);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            i.putExtra("open_full", true);
            app.startActivity(i);
        } catch (Throwable ignored) {
        }
        try {
            Vibrator v = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.vibrate(VibrationEffect.createOneShot(24, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Throwable ignored) {
        }
    }

    private void fireStop() {
        try {
            Vibrator v = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.vibrate(VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Throwable ignored) {
        }
        Runnable r = onStop;
        if (r != null) r.run();
    }

    private WindowManager.LayoutParams lp(int gravity, int y, int marginDp) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams();
        p.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        p.format = android.graphics.PixelFormat.TRANSLUCENT;
        p.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        p.gravity = gravity;
        p.width = Theme.dpi(app, 58);
        p.height = Theme.dpi(app, 58);
        p.y = y;
        p.x = Theme.dpi(app, marginDp);
        return p;
    }

    public void hide() {
        if (!shown) return;
        shown = false;
        try { if (taskBall != null) wm.removeView(taskBall); } catch (Throwable ignored) {}
        try { if (stopBall != null) wm.removeView(stopBall); } catch (Throwable ignored) {}
        taskBall = null;
        stopBall = null;
        if (pulse != null) { pulse.cancel(); pulse = null; }
    }

    // ---- 任务球 ----
    private static class TaskBallView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tx = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float phase = 0f;
        private ValueAnimator anim;
        private final String label;
        private final Runnable open;
        private float downX, downY;
        private boolean moved = false;

        TaskBallView(Context c, String label, Runnable open) {
            super(c);
            this.label = label == null ? "任务中" : label;
            this.open = open;
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Theme.dp(c, 1.2f));
            edge.setColor(Theme.BORDER);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeCap(Paint.Cap.ROUND);
            arc.setStrokeWidth(Theme.dp(c, 2.2f));
            tx.setColor(Theme.TXT);
            tx.setTextAlign(Paint.Align.CENTER);
            tx.setTypeface(Typeface.MONOSPACE);
            tx.setTextSize(Theme.dp(c, 10f));
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(1400);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(a -> {
                phase = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    moved = false;
                    animate().scaleX(0.88f).scaleY(0.88f).setDuration(90).start();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > Theme.dp(getContext(), 12)) moved = true;
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean tap = e.getActionMasked() == MotionEvent.ACTION_UP && !moved;
                    animate().scaleX(1f).scaleY(1f).setDuration(150)
                            .setInterpolator(new android.view.animation.OvershootInterpolator(1.6f)).start();
                    if (tap && open != null) open.run();
                    return true;
                }
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (anim != null && !anim.isStarted()) anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) anim.cancel();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f - Theme.dp(getContext(), 3f);
            bg.setColor(Theme.IS_NIGHT ? 0xF2101216 : 0xF7FFFFFF);
            cv.drawCircle(cx, cy, r, bg);
            cv.drawCircle(cx, cy, r, edge);
            // 单色旋转弧
            float start = phase * 360f;
            arc.setColor(Theme.ACCENT);
            cv.drawArc(cx - r + Theme.dp(getContext(), 4f), cy - r + Theme.dp(getContext(), 4f),
                    cx + r - Theme.dp(getContext(), 4f), cy + r - Theme.dp(getContext(), 4f), start, 82, false, arc);
            // 中心：486 等宽字
            cv.drawText("486", cx, cy + Theme.dp(getContext(), 3.4f), tx);
        }
    }

    // ---- 强停球：按住 0.5 秒 ----
    private static class StopBallView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sq = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float progress = 0f;
        private boolean holding = false;
        private ValueAnimator holdAnim;
        private final Runnable fire;
        private boolean fired = false;

        StopBallView(Context c, Runnable fire) {
            super(c);
            this.fire = fire;
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Theme.dp(c, 1.6f));
            edge.setColor(Theme.DANGER);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeCap(Paint.Cap.ROUND);
            ring.setStrokeWidth(Theme.dp(c, 2.8f));
            ring.setColor(Theme.DANGER);
            ringBg.setStyle(Paint.Style.STROKE);
            ringBg.setStrokeWidth(Theme.dp(c, 2.8f));
            ringBg.setColor(Theme.alpha(Theme.DANGER, 0.22f));
            sq.setColor(Theme.DANGER);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    holding = true;
                    fired = false;
                    progress = 0f;
                    animate().scaleX(1.06f).scaleY(1.06f).setDuration(110).start();
                    startHold();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    boolean was = fired;
                    cancelHold();
                    holding = false;
                    animate().scaleX(1f).scaleY(1f).setDuration(130).start();
                    if (!was) {
                        progress = 0f;
                        invalidate();
                    }
                    return true;
            }
            return super.onTouchEvent(e);
        }

        private void startHold() {
            if (holdAnim != null) holdAnim.cancel();
            holdAnim = ValueAnimator.ofFloat(0f, 1f);
            holdAnim.setDuration(500);
            holdAnim.addUpdateListener(a -> {
                progress = (float) a.getAnimatedValue();
                invalidate();
            });
            holdAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    if (holding && progress >= 0.99f) {
                        fired = true;
                        fire.run();
                    }
                }
            });
            holdAnim.start();
        }

        private void cancelHold() {
            if (holdAnim != null) {
                holdAnim.cancel();
                holdAnim = null;
            }
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f - Theme.dp(getContext(), 3f);
            bg.setColor(Theme.IS_NIGHT ? 0xF01A1418 : 0xF9FFFFFF);
            cv.drawCircle(cx, cy, r, bg);
            float er = r - Theme.dp(getContext(), 1.2f);
            cv.drawCircle(cx, cy, er, edge);
            float rr = r - Theme.dp(getContext(), 5.5f);
            cv.drawCircle(cx, cy, rr, ringBg);
            if (progress > 0f) cv.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, -90, 360 * progress, false, ring);
            // 中央停止方块
            float s = Theme.dp(getContext(), 5.4f);
            cv.drawRoundRect(cx - s, cy - s, cx + s, cy + s, Theme.dp(getContext(), 1.6f), Theme.dp(getContext(), 1.6f), sq);
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelHold();
            super.onDetachedFromWindow();
        }
    }
}