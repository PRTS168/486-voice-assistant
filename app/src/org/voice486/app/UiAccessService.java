package org.voice486.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 486 通用屏幕操作无障碍服务：只暴露通用的“观察 + 点击/长按/输入/滚动/手势/系统导航”原语，
 * 不针对某个 App 写专用工具。用户必须在系统设置中主动开启，可随时关闭。
 */
public class UiAccessService extends AccessibilityService {
    private static final String TAG = "486UiAccess";
    static volatile UiAccessService INSTANCE;
    private volatile String lastPkg = "";
    private final Handler main = new Handler(Looper.getMainLooper());

    public static boolean ready() {
        return INSTANCE != null;
    }

    public static String currentPackageGuess() {
        UiAccessService s = INSTANCE;
        return s == null ? "" : s.lastPkg;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        INSTANCE = this;
        Log.i(TAG, "accessibility service connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        try {
            if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    || event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                CharSequence p = event.getPackageName();
                if (p != null && p.length() > 0) lastPkg = p.toString();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (INSTANCE == this) INSTANCE = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (INSTANCE == this) INSTANCE = null;
        super.onDestroy();
    }

    AccessibilityNodeInfo rootSafe() {
        AccessibilityNodeInfo active = null;
        try {
            java.util.List<AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) {
                for (AccessibilityWindowInfo w : ws) {
                    if (w == null) continue;
                    try {
                        if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && w.isActive()) {
                            AccessibilityNodeInfo rr = w.getRoot();
                            if (rr != null) active = rr;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (active != null) return active;
        try {
            return getRootInActiveWindow();
        } catch (Throwable t) {
            return null;
        }
    }

    boolean clickGesture(final float x, final float y, final long durationMs) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        Runnable r = () -> {
            try {
                Path path = new Path();
                float cx = clampX(x), cy = clampY(y);
                float nx = cx + 1f <= maxX() ? cx + 1f : Math.max(0f, cx - 1f);
                float ny = cy + 1f <= maxY() ? cy + 1f : Math.max(0f, cy - 1f);
                path.moveTo(cx, cy);
                path.lineTo(nx, ny);
                long dur = Math.max(60, Math.min(3000, durationMs));
                GestureDescription.StrokeDescription stroke =
                        new GestureDescription.StrokeDescription(path, 0, dur);
                GestureDescription.Builder b = new GestureDescription.Builder();
                b.addStroke(stroke);
                boolean accepted = dispatchGesture(b.build(), new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription g) {
                        ok.set(true);
                        latch.countDown();
                    }

                    @Override
                    public void onCancelled(GestureDescription g) {
                        ok.set(false);
                        latch.countDown();
                    }
                }, null);
                if (!accepted) {
                    ok.set(false);
                    latch.countDown();
                }
            } catch (Throwable t) {
                ok.set(false);
                latch.countDown();
            }
        };
        main.post(r);
        try {
            boolean done = latch.await(2500, TimeUnit.MILLISECONDS);
            if (!done) return false;
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return false;
        }
        return ok.get() && !Chat.isCancelRequested();
    }

    boolean swipeGesture(final float x1, final float y1, final float x2, final float y2, final long durationMs) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        Runnable r = () -> {
            try {
                Path path = new Path();
                path.moveTo(clampX(x1), clampY(y1));
                path.lineTo(clampX(x2), clampY(y2));
                GestureDescription.StrokeDescription stroke =
                        new GestureDescription.StrokeDescription(path, 0, Math.max(80, Math.min(3000, durationMs)));
                GestureDescription.Builder b = new GestureDescription.Builder();
                b.addStroke(stroke);
                boolean accepted = dispatchGesture(b.build(), new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription g) {
                        ok.set(true);
                        latch.countDown();
                    }

                    @Override
                    public void onCancelled(GestureDescription g) {
                        ok.set(false);
                        latch.countDown();
                    }
                }, null);
                if (!accepted) {
                    ok.set(false);
                    latch.countDown();
                }
            } catch (Throwable t) {
                ok.set(false);
                latch.countDown();
            }
        };
        main.post(r);
        try {
            boolean done = latch.await(3500, TimeUnit.MILLISECONDS);
            if (!done) return false;
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return false;
        }
        return ok.get() && !Chat.isCancelRequested();
    }

    boolean globalAction(final int action) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        main.post(() -> {
            try {
                ok.set(performGlobalAction(action));
            } catch (Throwable ignored) {
            }
            latch.countDown();
        });
        try {
            latch.await(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return ok.get();
    }

    private float maxX() {
        return Math.max(0, getResources().getDisplayMetrics().widthPixels - 1);
    }

    private float maxY() {
        return Math.max(0, getResources().getDisplayMetrics().heightPixels - 1);
    }

    private float clampX(float x) {
        return Math.max(0f, Math.min(maxX(), x));
    }

    private float clampY(float y) {
        return Math.max(0f, Math.min(maxY(), y));
    }
}