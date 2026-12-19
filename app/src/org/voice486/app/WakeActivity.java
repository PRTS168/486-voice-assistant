package org.voice486.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 486 语音半窗 v0.4.3（Siri 式轻量浮卡，不打断前台应用）。
 * - 紧凑态：底部居中小浮卡，仅保留 波形 / 状态 / 识别文字 / 最近一步 / 可展开的回答 / 倒计时线，不挡视野；
 * - 全屏：点击「全屏」带过渡动效打开 486 工作应用 MainActivity，并定位到本次语音会话；
 * - 动效：弹性入场、下拉关闭回弹、状态文字切换、波形四态平滑起势、回答卡展开/收起高度动画、悬浮球按压反馈；
 * - 亮暗双主题跟随 Theme；纯 Canvas 波形；无表情符号；回答完成后极简 TTS 朗读要点。
 * 唤醒 → 边说边显示 → 停顿自动发送 → 流式回答 → 5 秒内可继续追问 → 8 秒无语音自动退出。
 * 模式感知：跟随主界面当前模式（聊天 / 工作）与权限档，语音会话为 voice_<mode>，不打断主界面当前会话。
 */
public class WakeActivity extends Activity {
    private static final int IDLE_FIRST = 8000;
    private static final int IDLE_FOLLOWUP = 5000;
    private static final int ANSWER_H_COLLAPSED = 104;
    private static final int ANSWER_H_EXPANDED = 268;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private View panel, dim, compactBody, fullView;
    private View countBar, fullCountBar;
    private WaveView wave, fullWave;
    private TextView stateTv, partialTv, stepsTv, hintTv, srcTv, modeTv, permTv, answerModelTv, toggleAnswerTv, answerTv;
    private TextView fullStateTv, fullPartialTv, fullStepsTv, fullHintTv, fullSrcTv, fullModeTv, fullPermTv, fullModelTv;
    private LinearLayout answerCard, fullAnswerCard;
    private ScrollView answerScroll, fullScroll;
    private FrameLayout fullAnswerBox;
    private Md.MdView fullMd;
    private Stt stt;
    private Stt.MicSession mic;
    private Chat.Task task;
    private AlertDialog confirmDialog;
    private CountDownLatch confirmLatch;
    private volatile boolean confirmResult = false;
    private final Object confirmLock = new Object();
    private int taskSeq = 0;
    private String sessionId;
    private final StringBuilder answer = new StringBuilder();
    private final StringBuilder steps = new StringBuilder();
    private boolean finished = false;
    private String src = "voice";
    private String mode = "chat";
    private long lastIntentAt = 0;
    private int state = 0; // 0 聆听 1 思考 2 回答 3 追问聆听
    private int currentIdleMs = IDLE_FIRST;
    private ValueAnimator countAnim;
    private ValueAnimator answerHeightAnim;
    private boolean answerShown = false;
    private boolean stepsShown = false;
    private boolean fullscreen = false;
    private boolean answerExpanded = false;
    private boolean dismissing = false;
    private boolean launchingApp = false;
    private boolean launchFull = false;
    private boolean handoff = false;
    private int listenSeq = 0;
    private int closeSeq = 0;
    private FrameLayout actionBtn, fullActionBtn;
    private Icons.IconView actionIcon, fullActionIcon;
    private LinearLayout fullSuggest;
    private long fullRenderAt = 0;
    private String lastAnswerPlain = "";
    // 极简 TTS：回答完成后朗读精简文本（限长 + 去 Markdown），播完再开始追问倒计时
    private TextToSpeech tts;
    private boolean ttsReady = false, ttsFailed = false, ttsSpeaking = false;
    private String pendingTts = null;
    private Runnable afterSpeak = null;
    private static final int TTS_MAX_CHARS = 180;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Theme.apply(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        // 全屏/半窗统一使用主题色状态栏，全屏时与 BG0 无缝衔接
        Theme.styleWindow(this);
        Kws.paused = true;
        mode = Store.mode(this);
        handleIntent(getIntent());
        buildUi();
        initTts();
        String q0 = getIntent() == null ? null : getIntent().getStringExtra("q");
        if (q0 == null || q0.isEmpty()) ui.postDelayed(() -> beginListen(IDLE_FIRST, true, 280), 260);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (launchingApp) return;
        if (System.currentTimeMillis() - lastIntentAt < 800) return;
        mode = Store.mode(this);
        handleIntent(intent);
        // 无论当前在聆听/思考/回答/追问，新的唤醒都先干净重置，允许随时打断
        stopTts();
        cancelWork();
        resetUi();
        updateHeader();
        setState(0);
        String q = intent == null ? null : intent.getStringExtra("q");
        if (q == null || q.isEmpty()) ui.postDelayed(() -> beginListen(IDLE_FIRST, true, 0), 150);
    }

    private void handleIntent(Intent in) {
        lastIntentAt = System.currentTimeMillis();
        if (in != null) {
            String s = in.getStringExtra("src");
            if (s != null && !s.isEmpty()) src = s;
            if (in.getBooleanExtra("full", false)) launchFull = true;
            String q = in.getStringExtra("q");
            if (q != null && !q.isEmpty()) ui.postDelayed(() -> send(q), 360);
        }
    }

    // ---------------- UI ----------------
    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.TRANSPARENT);

        dim = new View(this);
        // Siri 式轻遮罩：只做轻微压暗，不挡视线
        dim.setBackgroundColor(Theme.IS_NIGHT ? 0x66000000 : 0x24080B12);
        dim.setOnClickListener(v -> animateDismiss());
        root.addView(dim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dim.setAlpha(0f);

        panel = buildPanel();
        panel.setBackground(Theme.roundStroke(Theme.SHEET, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 26)));
        panel.setElevation(Theme.dp(this, 20));
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.gravity = Gravity.BOTTOM;
        pp.leftMargin = Theme.dpi(this, 12);
        pp.rightMargin = Theme.dpi(this, 12);
        pp.bottomMargin = Theme.dpi(this, 24);
        panel.setPivotX(540);
        panel.setPivotY(2000);
        root.addView(panel, pp);

        fullView = buildFull();
        fullView.setVisibility(View.GONE);
        root.addView(fullView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        updateHeader();
        updateActionUi();
        if (launchFull) {
            // 从 486 主界面麦克风进入：直接展示全屏语音对话；返回/收起时再落成半窗浮卡
            fullscreen = true;
            panel.setVisibility(View.INVISIBLE);
            dim.setVisibility(View.INVISIBLE);
            fullView.setVisibility(View.VISIBLE);
        }

        setContentView(root);
        // 状态栏/导航栏跟随主题；不使用 FLAG_BLUR_BEHIND（本机 ROM 上会把浅色状态栏染黑）
        try {
            WindowManager.LayoutParams wlp = getWindow().getAttributes();
            wlp.dimAmount = 0f;
            getWindow().setAttributes(wlp);
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            Theme.styleWindow(this);
        } catch (Throwable ignored) {
        }

        if (launchFull) {
            fullView.setAlpha(0f);
            fullView.setTranslationY(Theme.dp(this, 16));
            fullView.setScaleX(0.985f);
            fullView.setScaleY(0.985f);
            fullView.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(280).setInterpolator(new PathInterpolator(0.18f, 0.92f, 0.24f, 1f)).start();
        } else {
            // 入场：轻遮罩淡入 + 浮卡弹性上浮（缩放 + 位移 + 透明度）
            dim.animate().alpha(1f).setDuration(220).start();
            panel.setAlpha(0f);
            panel.setTranslationY(Theme.dp(this, 56));
            panel.setScaleX(0.94f);
            panel.setScaleY(0.94f);
            panel.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(340)
                    .setInterpolator(new PathInterpolator(0.18f, 0.92f, 0.24f, 1f))
                    .start();
        }
    }

    private View buildPanel() {
        LinearLayout p = Theme.col(this);
        p.setPadding(0, 0, 0, 0);

        // ===== 顶部拖拽区：迷你拖条 + 头部 =====
        LinearLayout dragZone = Theme.col(this);
        dragZone.setPadding(Theme.dpi(this, 18), Theme.dpi(this, 8), Theme.dpi(this, 14), 0);

        View bar = new View(this);
        bar.setBackground(Theme.roundStroke(Theme.alpha(Theme.TXT_DIM, 0.45f), 0, 0, Theme.dp(this, 2)));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Theme.dpi(this, 34), Theme.dpi(this, 4));
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        bp.bottomMargin = Theme.dpi(this, 9);
        dragZone.addView(bar, bp);

        LinearLayout head = Theme.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        srcTv = Theme.tvBold(this, "语音唤醒", 11, Theme.TXT_DIM);
        srcTv.setTypeface(Theme.MONO);
        head.addView(srcTv);
        head.addView(Theme.hspace(this, 7));
        modeTv = Theme.tag(this, "聊天", Theme.T1);
        head.addView(modeTv);
        head.addView(Theme.hspace(this, 5));
        permTv = Theme.tag(this, "基础", Theme.T0);
        head.addView(permTv);
        head.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        // 全屏按钮：Siri 式小浮卡 → 打开 486 工作应用全屏会话（带过渡动效）
        TextView fullBtn = Theme.tvBold(this, "全屏", 10.5f, Theme.ACCENT);
        fullBtn.setGravity(Gravity.CENTER);
        fullBtn.setPadding(Theme.dpi(this, 10), Theme.dpi(this, 5), Theme.dpi(this, 10), Theme.dpi(this, 5));
        fullBtn.setBackground(Theme.roundStroke(Theme.alpha(Theme.ACCENT, 0.10f), Theme.alpha(Theme.ACCENT, 0.34f), Theme.dpi(this, 1), Theme.dp(this, 8)));
        fullBtn.setClickable(true);
        Theme.pressAnim(fullBtn);
        fullBtn.setOnClickListener(v -> openAppFull());
        head.addView(fullBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        head.addView(Theme.hspace(this, 6));

        FrameLayout closeWrap = new FrameLayout(this);
        closeWrap.setBackground(Theme.roundStroke(Theme.SURFACE2, Theme.BORDER_SOFT, Theme.dpi(this, 1), Theme.dp(this, 8)));
        closeWrap.addView(Icons.view(this, Icons.CLOSE, 14, Theme.TXT_DIM), new FrameLayout.LayoutParams(Theme.dpi(this, 14), Theme.dpi(this, 14), Gravity.CENTER));
        closeWrap.setOnClickListener(v -> animateDismiss());
        closeWrap.setClickable(true);
        Theme.pressAnim(closeWrap);
        head.addView(closeWrap, new LinearLayout.LayoutParams(Theme.dpi(this, 28), Theme.dpi(this, 28)));
        dragZone.addView(head);
        p.addView(dragZone);
        updateHeader();

        // ===== 主行：小波形 + 状态 / 识别文字（单行紧凑，像 Siri 的底部条） =====
        LinearLayout mainRow = Theme.row(this);
        mainRow.setGravity(Gravity.CENTER_VERTICAL);
        mainRow.setClickable(true);
        mainRow.setOnClickListener(v -> bargeIn());
        mainRow.setPadding(Theme.dpi(this, 16), Theme.dpi(this, 8), Theme.dpi(this, 16), Theme.dpi(this, 8));
        wave = new WaveView(this);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(Theme.dpi(this, 62), Theme.dpi(this, 40));
        wp.rightMargin = Theme.dpi(this, 12);
        mainRow.addView(wave, wp);

        LinearLayout col = Theme.col(this);
        stateTv = Theme.tvBold(this, "正在聆听", 11, Theme.ACCENT2);
        stateTv.setLetterSpacing(0.06f);
        col.addView(stateTv);
        partialTv = Theme.tvBold(this, "", 15.5f, Theme.TXT);
        partialTv.setMaxLines(2);
        partialTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        partialTv.setLineSpacing(0, 1.1f);
        LinearLayout.LayoutParams ptp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ptp.topMargin = Theme.dpi(this, 2);
        col.addView(partialTv, ptp);
        mainRow.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        actionBtn = buildActionButton(40, 18, false);
        LinearLayout.LayoutParams abp = new LinearLayout.LayoutParams(Theme.dpi(this, 40), Theme.dpi(this, 40));
        abp.leftMargin = Theme.dpi(this, 10);
        mainRow.addView(actionBtn, abp);
        p.addView(mainRow);

        // ===== 最近一步（紧凑态只显示最新 1 行） =====
        stepsTv = Theme.mono(this, "", 10.5f, Theme.TXT_DIM);
        stepsTv.setVisibility(View.GONE);
        stepsTv.setMaxLines(1);
        stepsTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        stepsTv.setPadding(Theme.dpi(this, 16), 0, Theme.dpi(this, 16), Theme.dpi(this, 4));
        p.addView(stepsTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 回答卡（默认收起高度，点「展开」拉高） =====
        answerScroll = new ScrollView(this);
        answerScroll.setVerticalScrollBarEnabled(false);
        answerScroll.setFillViewport(false);
        answerCard = Theme.col(this);
        answerCard.setPadding(Theme.dpi(this, 10), Theme.dpi(this, 9), Theme.dpi(this, 10), Theme.dpi(this, 9));
        answerCard.setClickable(true);
        answerCard.setOnClickListener(v -> bargeIn());
        answerScroll.addView(answerCard, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout aHead = Theme.row(this);
        aHead.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        dot.setBackground(Theme.circle(Theme.ACCENT));
        aHead.addView(dot, new LinearLayout.LayoutParams(Theme.dpi(this, 5), Theme.dpi(this, 5)));
        aHead.addView(Theme.hspace(this, 6));
        answerModelTv = Theme.mono(this, "486", 9.5f, Theme.TXT_FAINT);
        aHead.addView(answerModelTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        toggleAnswerTv = Theme.tvBold(this, "展开", 10, Theme.ACCENT);
        toggleAnswerTv.setPadding(Theme.dpi(this, 8), Theme.dpi(this, 2), Theme.dpi(this, 2), Theme.dpi(this, 2));
        toggleAnswerTv.setVisibility(View.GONE);
        toggleAnswerTv.setOnClickListener(v -> setAnswerExpanded(!answerExpanded));
        aHead.addView(toggleAnswerTv);
        answerCard.addView(aHead);
        answerTv = Theme.tv(this, "", 14, Theme.TXT);
        answerTv.setLineSpacing(Theme.dp(this, 2.5f), 1f);
        LinearLayout.LayoutParams atp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        atp.topMargin = Theme.dpi(this, 4);
        answerCard.addView(answerTv, atp);
        answerScroll.setBackground(Theme.roundStroke(Theme.INSET, Theme.BORDER_SOFT, Theme.dpi(this, 1), Theme.dp(this, 12)));
        answerScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dpi(this, ANSWER_H_COLLAPSED));
        ap.leftMargin = Theme.dpi(this, 12);
        ap.rightMargin = Theme.dpi(this, 12);
        ap.bottomMargin = Theme.dpi(this, 8);
        p.addView(answerScroll, ap);

        hintTv = Theme.tv(this, "说完停顿自动发送 · 8 秒无语音退出", 10, Theme.TXT_FAINT);
        hintTv.setGravity(Gravity.CENTER);
        hintTv.setTypeface(Theme.MONO);
        hintTv.setPadding(Theme.dpi(this, 16), 0, Theme.dpi(this, 16), Theme.dpi(this, 9));
        p.addView(hintTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 底部倒计时细线（贴合浮卡底边）
        FrameLayout track = new FrameLayout(this);
        track.setBackgroundColor(Theme.BORDER_SOFT);
        countBar = new View(this);
        countBar.setBackgroundColor(Theme.ACCENT2);
        countBar.setPivotX(0f);
        countBar.setScaleX(0f);
        track.addView(countBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.addView(track, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(Theme.dpi(this, 2), 2)));

        // 下拉关闭手势（顶部拖拽区：跟手 + 松手回弹/关闭）
        dragZone.setOnTouchListener(new View.OnTouchListener() {
            float downY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = e.getRawY();
                        panel.animate().cancel();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dy = Math.max(0f, e.getRawY() - downY);
                        panel.setTranslationY(dy);
                        float h = panel.getHeight() > 0 ? panel.getHeight() : 1f;
                        dim.setAlpha(Math.max(0.25f, 1f - dy / h));
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        float dy = panel.getTranslationY();
                        if (dy > Theme.dp(WakeActivity.this, 56)) {
                            animateDismiss();
                        } else {
                            panel.animate().translationY(0f).alpha(1f).setDuration(240)
                                    .setInterpolator(new OvershootInterpolator(1.1f)).start();
                            dim.animate().alpha(1f).setDuration(180).start();
                        }
                        return true;
                    }
                }
                return false;
            }
        });
        return p;
    }

    /** 全屏会话视图：与大厂语音助手一致，放大波形 + 可滚动步骤 + Markdown 回答。 */
    private View buildFull() {
        LinearLayout root = Theme.col(this);
        root.setBackgroundColor(Theme.BG0);
        root.setClickable(true);

        LinearLayout p = Theme.col(this);
        p.setPadding(Theme.dpi(this, 16), Theme.dpi(this, 10), Theme.dpi(this, 14), 0);

        // 顶栏
        LinearLayout head = Theme.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout back = new FrameLayout(this);
        back.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 10)));
        back.addView(Icons.view(this, Icons.BACK, 17, Theme.TXT), new FrameLayout.LayoutParams(Theme.dpi(this, 17), Theme.dpi(this, 17), Gravity.CENTER));
        back.setClickable(true);
        Theme.pressAnim(back);
        back.setOnClickListener(v -> collapseFullscreen());
        head.addView(back, new LinearLayout.LayoutParams(Theme.dpi(this, 36), Theme.dpi(this, 36)));

        LinearLayout titleCol = Theme.col(this);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = Theme.dpi(this, 12);
        titleCol.addView(Theme.tvBold(this, "486", 19, Theme.TXT));
        LinearLayout tags = Theme.row(this);
        tags.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tgp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tgp.topMargin = Theme.dpi(this, 3);
        fullSrcTv = Theme.mono(this, "语音唤醒", 10, Theme.TXT_DIM);
        tags.addView(fullSrcTv);
        tags.addView(Theme.hspace(this, 6));
        fullModeTv = Theme.tag(this, "聊天", Theme.T1);
        tags.addView(fullModeTv);
        tags.addView(Theme.hspace(this, 4));
        fullPermTv = Theme.tag(this, "基础", Theme.T0);
        tags.addView(fullPermTv);
        titleCol.addView(tags, tgp);
        head.addView(titleCol, tp);

        FrameLayout closeWrap = new FrameLayout(this);
        closeWrap.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 10)));
        closeWrap.addView(Icons.view(this, Icons.CLOSE, 16, Theme.TXT_DIM), new FrameLayout.LayoutParams(Theme.dpi(this, 16), Theme.dpi(this, 16), Gravity.CENTER));
        closeWrap.setOnClickListener(v -> animateDismiss());
        closeWrap.setClickable(true);
        Theme.pressAnim(closeWrap);
        head.addView(closeWrap, new LinearLayout.LayoutParams(Theme.dpi(this, 36), Theme.dpi(this, 36)));
        p.addView(head);

        // 可滚动主体
        fullScroll = new ScrollView(this);
        fullScroll.setVerticalScrollBarEnabled(false);
        fullScroll.setFillViewport(true);
        LinearLayout body = Theme.col(this);
        body.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
        body.setPadding(0, Theme.dpi(this, 14), 0, Theme.dpi(this, 22));
        fullScroll.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        fullScroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (v.getHeight() > 0) body.setMinimumHeight(v.getHeight());
        });

        // 声波舞台：浅色胶囊底 + 大号波形，全屏语音主视觉
        FrameLayout stage = new FrameLayout(this);
        stage.setBackground(Theme.roundStroke(Theme.alpha(Theme.ACCENT, Theme.IS_NIGHT ? 0.09f : 0.06f),
                Theme.alpha(Theme.ACCENT, 0.20f), Theme.dpi(this, 1), Theme.dp(this, 34)));
        fullWave = new WaveView(this);
        FrameLayout.LayoutParams fwlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        fwlp.leftMargin = Theme.dpi(this, 26);
        fwlp.rightMargin = Theme.dpi(this, 26);
        stage.addView(fullWave, fwlp);
        LinearLayout.LayoutParams fwp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dpi(this, 152));
        fwp.leftMargin = Theme.dpi(this, 16);
        fwp.rightMargin = Theme.dpi(this, 16);
        fwp.topMargin = Theme.dpi(this, 8);
        body.addView(stage, fwp);

        fullStateTv = Theme.tvBold(this, "正在聆听", 13, Theme.ACCENT2);
        fullStateTv.setGravity(Gravity.CENTER);
        fullStateTv.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams fsp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fsp.topMargin = Theme.dpi(this, 16);
        body.addView(fullStateTv, fsp);

        fullPartialTv = Theme.tvBold(this, "", 21, Theme.TXT);
        fullPartialTv.setGravity(Gravity.CENTER);
        fullPartialTv.setLineSpacing(0, 1.18f);
        fullPartialTv.setMinHeight(Theme.dpi(this, 34));
        fullPartialTv.setPadding(Theme.dpi(this, 20), 0, Theme.dpi(this, 20), 0);
        LinearLayout.LayoutParams fpp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fpp.topMargin = Theme.dpi(this, 10);
        body.addView(fullPartialTv, fpp);

        // 空状态示例指令：点一下直接问（填满全屏语音的空白区，降低首次使用门槛）
        fullSuggest = Theme.col(this);
        fullSuggest.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams fsg = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fsg.topMargin = Theme.dpi(this, 22);
        fsg.leftMargin = Theme.dpi(this, 16);
        fsg.rightMargin = Theme.dpi(this, 16);
        TextView sgCap = Theme.mono(this, "试试这样说", 10, Theme.TXT_FAINT);
        sgCap.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams sgp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sgp.bottomMargin = Theme.dpi(this, 8);
        fullSuggest.addView(sgCap, sgp);
        String[][] vSugg = {
                {"现在几点", "现在几点了？"}, {"打开微信", "打开微信"}, {"今天天气", "今天绥化天气怎么样？"},
                {"手机应用", "我手机里有哪些应用？"}, {"手电筒", "打开手电筒"}, {"设备电量", "看看设备电量"}
        };
        for (int r = 0; r < 2; r++) {
            LinearLayout sgRow = Theme.row(this);
            sgRow.setGravity(Gravity.CENTER_VERTICAL);
            if (r > 0) {
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = Theme.dpi(this, 8);
                fullSuggest.addView(sgRow, rlp);
            } else {
                fullSuggest.addView(sgRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            for (int c = 0; c < 3; c++) {
                int i = r * 3 + c;
                final String query = vSugg[i][1];
                TextView chip = Theme.tvBold(this, vSugg[i][0], 12, Theme.TXT);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(Theme.dpi(this, 6), Theme.dpi(this, 11), Theme.dpi(this, 6), Theme.dpi(this, 11));
                chip.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 12)));
                chip.setClickable(true);
                Theme.pressAnim(chip);
                chip.setOnClickListener(v -> quickVoiceAsk(query));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) clp.leftMargin = Theme.dpi(this, 7);
                sgRow.addView(chip, clp);
            }
        }
        body.addView(fullSuggest, fsg);

        fullStepsTv = Theme.mono(this, "", 11.5f, Theme.TXT_DIM);
        fullStepsTv.setVisibility(View.GONE);
        fullStepsTv.setLineSpacing(Theme.dp(this, 3), 1f);
        fullStepsTv.setPadding(Theme.dpi(this, 12), Theme.dpi(this, 10), Theme.dpi(this, 12), Theme.dpi(this, 10));
        fullStepsTv.setBackground(Theme.roundStroke(Theme.INSET, Theme.BORDER_SOFT, Theme.dpi(this, 1), Theme.dp(this, 10)));
        LinearLayout.LayoutParams fst = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fst.topMargin = Theme.dpi(this, 14);
        body.addView(fullStepsTv, fst);

        fullAnswerCard = Theme.col(this);
        fullAnswerCard.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 16)));
        fullAnswerCard.setPadding(Theme.dpi(this, 14), Theme.dpi(this, 12), Theme.dpi(this, 14), Theme.dpi(this, 14));
        LinearLayout ah = Theme.row(this);
        ah.setGravity(Gravity.CENTER_VERTICAL);
        View sdot = new View(this);
        sdot.setBackground(Theme.circle(Theme.ACCENT));
        ah.addView(sdot, new LinearLayout.LayoutParams(Theme.dpi(this, 6), Theme.dpi(this, 6)));
        ah.addView(Theme.hspace(this, 6));
        fullModelTv = Theme.mono(this, "486", 10, Theme.TXT_FAINT);
        ah.addView(fullModelTv);
        fullAnswerCard.addView(ah);
        fullAnswerBox = new FrameLayout(this);
        LinearLayout.LayoutParams fap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fap.topMargin = Theme.dpi(this, 8);
        fullAnswerCard.addView(fullAnswerBox, fap);
        fullMd = new Md.MdView(this);
        fullAnswerBox.addView(fullMd, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        fullAnswerCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams fac = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fac.topMargin = Theme.dpi(this, 14);
        body.addView(fullAnswerCard, fac);

        p.addView(fullScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout actRow = Theme.row(this);
        actRow.setGravity(Gravity.CENTER_HORIZONTAL);
        fullActionBtn = buildActionButton(60, 24, true);
        LinearLayout.LayoutParams fabp = new LinearLayout.LayoutParams(Theme.dpi(this, 60), Theme.dpi(this, 60));
        fabp.topMargin = Theme.dpi(this, 8);
        actRow.addView(fullActionBtn, fabp);
        p.addView(actRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fullHintTv = Theme.tv(this, "说完停顿自动发送 · 8 秒无语音退出", 10.5f, Theme.TXT_FAINT);
        fullHintTv.setGravity(Gravity.CENTER);
        fullHintTv.setTypeface(Theme.MONO);
        fullHintTv.setPadding(0, Theme.dpi(this, 8), 0, Theme.dpi(this, 10));
        p.addView(fullHintTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 底部倒计时细线
        FrameLayout track = new FrameLayout(this);
        track.setBackgroundColor(Theme.BORDER_SOFT);
        fullCountBar = new View(this);
        fullCountBar.setBackgroundColor(Theme.ACCENT2);
        fullCountBar.setPivotX(0f);
        fullCountBar.setScaleX(0f);
        track.addView(fullCountBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.addView(track, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(Theme.dpi(this, 2), 2)));

        root.addView(p, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return root;
    }

    // ---------------- 主操作按钮（说完了发送 / 停止打断 / 待听） ----------------
    private FrameLayout buildActionButton(int sizeDp, int iconDp, boolean isFull) {
        FrameLayout btn = new FrameLayout(this);
        btn.setClickable(true);
        Icons.IconView icon = (Icons.IconView) Icons.view(this, Icons.MIC, iconDp, Theme.TXT_FAINT);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(Theme.dpi(this, iconDp), Theme.dpi(this, iconDp));
        ip.gravity = Gravity.CENTER;
        btn.addView(icon, ip);
        if (isFull) {
            fullActionIcon = icon;
        } else {
            actionIcon = icon;
        }
        Theme.pressAnim(btn);
        btn.setOnClickListener(v -> onActionClick());
        btn.setTag(sizeDp);
        return btn;
    }

    private void updateActionUi() {
        if (actionBtn == null && fullActionBtn == null) return;
        String partial = partialTv == null || partialTv.getText() == null ? "" : partialTv.getText().toString().trim();
        int kind, col, fill, stroke;
        boolean enabled;
        if (state == 1 || state == 2) {
            // 思考/回答/朗读中：停止并打断，立刻进入追问聆听
            kind = Icons.STOP; col = Theme.DANGER;
            fill = Theme.alpha(Theme.DANGER, 0.12f); stroke = Theme.alpha(Theme.DANGER, 0.48f); enabled = true;
        } else if (!partial.isEmpty()) {
            // 已识别到文字：点一下立即发送，不想等静音自动结束
            kind = Icons.SEND; col = Color.WHITE;
            fill = Theme.ACCENT; stroke = 0; enabled = true;
        } else {
            // 正在聆听、还没说话：麦克风待命（浅强调色圆环，视觉上是语音主按钮）
            kind = Icons.MIC; col = Theme.ACCENT;
            fill = Theme.alpha(Theme.ACCENT, Theme.IS_NIGHT ? 0.14f : 0.10f); stroke = Theme.alpha(Theme.ACCENT, Theme.IS_NIGHT ? 0.55f : 0.30f); enabled = false;
        }
        applyActionStyle(actionBtn, actionIcon, 20, kind, col, fill, stroke, enabled);
        applyActionStyle(fullActionBtn, fullActionIcon, 30, kind, col, fill, stroke, enabled);
    }

    private void applyActionStyle(FrameLayout btn, Icons.IconView icon, int radiusDp, int kind, int col, int fill, int stroke, boolean enabled) {
        if (btn == null) return;
        btn.setBackground(Theme.roundStroke(fill, stroke, stroke == 0 ? 0 : Theme.dpi(this, 1), Theme.dp(this, radiusDp)));
        btn.setAlpha(enabled ? 1f : 0.90f);
        if (icon != null) {
            icon.setIcon(kind);
            icon.setColor(col);
        }
    }

    private void onActionClick() {
        if (finished || isFinishing() || dismissing || launchingApp) return;
        if (state == 1 || state == 2) {
            bargeIn();
            return;
        }
        String partial = partialTv == null || partialTv.getText() == null ? "" : partialTv.getText().toString().trim();
        if (!partial.isEmpty() && (state == 0 || state == 3)) {
            // 用户主动点「发送」：立刻结束收音并提问
            stopMic();
            stopCountdown();
            listenSeq++;
            send(partial);
        }
    }

    /** 全屏语音空状态的示例指令：跳过收音，直接提问。 */
    private void quickVoiceAsk(String q) {
        if (finished || isFinishing() || dismissing || launchingApp) return;
        if (state == 1 || state == 2 || q == null || q.trim().isEmpty()) return;
        closeSeq++;
        stopMic();
        stopCountdown();
        listenSeq++;
        send(q.trim());
    }

    /** 可取消的延时关闭：用户一旦继续操作（发送/打断/重新聆听）就作废。 */
    private void scheduleClose(long ms) {
        final int seq = ++closeSeq;
        ui.postDelayed(() -> {
            if (seq == closeSeq && !finished && !dismissing && !launchingApp) finish();
        }, ms);
    }

    // ---------------- 半窗 → 486 工作应用全屏（带过渡动效） ----------------
    /**
     * 点击「全屏」：停止收音/朗读，浮卡上移放大淡出，随后打开 486 工作应用 MainActivity 全屏，
     * 并把刚才的语音会话（chat/work 模式与 sessionId）带过去成为当前会话。
     * 若正处于思考/回答中：先取消当前请求（已生成的片段会落盘），再进应用查看完整会话。
     */
    private void openAppFull() {
        if (launchingApp || dismissing || finished) return;
        launchingApp = true;
        closeSeq++;
        listenSeq++;
        stopCountdown();
        stopTts();
        // 聊天模式还在生成时：不取消后台请求，交给主界面继续显示（完成后自动刷新）；
        // 工作模式可能涉及审批弹窗/步骤，不进后台交接，先取消再进应用查看已有记录。
        boolean hadTask = task != null && (state == 1 || state == 2);
        boolean canHandoff = "chat".equals(mode) && hadTask;
        if (canHandoff) {
            handoff = true;
            stopMic();
        } else {
            cancelWork();
        }
        final Intent it = new Intent(WakeActivity.this, MainActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        it.putExtra("open_full", true);
        it.putExtra("from_wake", true);
        it.putExtra("handoff", canHandoff);
        it.putExtra("open_mode", mode);
        String sid = sessionId;
        if (sid == null || sid.isEmpty()) {
            try { sid = Store.prefs(this).getString("voice_" + mode, ""); } catch (Throwable ignored) {}
        }
        if (sid != null && !sid.isEmpty()) it.putExtra("open_session", sid);
        // 浮卡向上轻推、微放大并淡出；轻遮罩同步淡出
        panel.animate().cancel();
        panel.setAlpha(1f);
        panel.setTranslationY(0f);
        panel.animate().alpha(0f).translationY(-Theme.dp(this, 26)).scaleX(1.03f).scaleY(1.03f)
                .setDuration(190).setInterpolator(new DecelerateInterpolator()).start();
        dim.animate().cancel();
        dim.animate().alpha(0f).setDuration(170).start();
        // 若刚取消过请求，留一点时间让已生成的文本落盘
        ui.postDelayed(() -> {
            if (finished) return;
            try {
                startActivity(it);
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
            } catch (Throwable ignored) {
            }
            finish();
        }, canHandoff ? 90 : (hadTask ? 320 : 170));
    }

    private void collapseFullscreen() {
        if (!fullscreen || dismissing || finished) return;
        fullscreen = false;
        syncCompactUi();
        dim.setVisibility(View.VISIBLE);
        dim.setAlpha(0f);
        panel.setVisibility(View.VISIBLE);
        panel.setTranslationY(Theme.dp(this, 16));
        panel.setAlpha(0f);
        panel.setScaleX(0.97f);
        panel.setScaleY(0.97f);
        panel.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(250).setInterpolator(new PathInterpolator(0.18f, 0.95f, 0.24f, 1f)).start();
        dim.animate().alpha(1f).setDuration(190).start();
        fullView.animate().cancel();
        fullView.animate().alpha(0f).translationY(Theme.dp(this, 20)).scaleX(0.98f).scaleY(0.98f)
                .setDuration(190).setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> { if (!fullscreen) { fullView.setVisibility(View.GONE); fullView.setAlpha(1f); fullView.setScaleX(1f); fullView.setScaleY(1f); } }).start();
    }

    private void syncFullUi() {
        applyHeader(fullSrcTv, fullModeTv, fullPermTv);
        fullModelTv.setText(answerModelText());
        fullPartialTv.setText(partialTv.getText());
        fullHintTv.setText(hintTv.getText());
        applyStateVisual(fullStateTv, state);
        if (stepsShown) {
            fullStepsTv.setVisibility(View.VISIBLE);
            fullStepsTv.setText(steps.toString().trim());
        } else {
            fullStepsTv.setVisibility(View.GONE);
        }
        if (answerShown) {
            fullAnswerCard.setVisibility(View.VISIBLE);
            fullMd.setMarkdown(answer.length() == 0 ? "正在生成…" : answer.toString());
            fullScroll.post(() -> fullScroll.fullScroll(View.FOCUS_DOWN));
        } else {
            fullAnswerCard.setVisibility(View.GONE);
        }
        updateActionUi();
        fullView.post(() -> {
            try { fullWave.setMode(waveModeFor(state)); } catch (Throwable ignored) {}
        });
    }

    private void syncCompactUi() {
        applyHeader(srcTv, modeTv, permTv);
        answerModelTv.setText(answerModelText());
        applyStateVisual(stateTv, state);
        wave.setMode(waveModeFor(state));
        updateActionUi();
    }

    private void applyHeader(TextView sTv, TextView mTv, TextView pTv) {
        if (sTv == null) return;
        if ("power".equals(src)) {
            sTv.setText("电源键");
            sTv.setTextColor(Theme.T2);
        } else if ("test".equals(src)) {
            sTv.setText("调试输入");
            sTv.setTextColor(Theme.TXT_DIM);
        } else if ("mic".equals(src)) {
            sTv.setText("麦克风");
            sTv.setTextColor(Theme.ACCENT);
        } else {
            sTv.setText("语音唤醒 · " + Kws.WAKE_WORD);
            sTv.setTextColor(Theme.ACCENT);
        }
        boolean work = "work".equals(mode);
        if (mTv != null) {
            mTv.setText(work ? "工作" : "聊天");
            int mc = work ? Theme.T2 : Theme.T1;
            mTv.setTextColor(mc);
            mTv.setBackground(Theme.roundStroke(Theme.alpha(mc, 0.10f), Theme.alpha(mc, 0.30f), Theme.dpi(this, 1), Theme.dp(this, 5)));
        }
        int lvl = work ? Store.permLevel(this) : Store.PERM_BASIC;
        boolean auto = lvl > 0 && Store.autoReview(this);
        String ptxt = Tools.levelNameOf(lvl) + (auto ? " · 自动" : (lvl > 0 ? " · 人工" : ""));
        int pc = auto ? Theme.ACCENT : Theme.levelColor(lvl);
        if (pTv != null) {
            pTv.setText(ptxt);
            pTv.setTextColor(pc);
            pTv.setBackground(Theme.roundStroke(Theme.alpha(pc, 0.10f), Theme.alpha(pc, 0.30f), Theme.dpi(this, 1), Theme.dp(this, 5)));
        }
    }

    private String answerModelText() {
        int lvl = "work".equals(mode) ? Store.permLevel(this) : Store.PERM_BASIC;
        boolean auto = lvl > 0 && Store.autoReview(this);
        return "486 · " + Store.providerName(this) + " / " + Store.model(this) + (auto ? " · 自动审核 " + Review.resolveModel(this) : "");
    }

    private void updateHeader() {
        applyHeader(srcTv, modeTv, permTv);
        if (fullSrcTv != null) applyHeader(fullSrcTv, fullModeTv, fullPermTv);
        if (answerModelTv != null) answerModelTv.setText(answerModelText());
        if (fullModelTv != null) fullModelTv.setText(answerModelText());
    }

    // ---------------- 倒计时进度线 ----------------
    private void startCountdown(int ms) {
        stopCountdown();
        if (ms <= 0) return;
        setCountScale(1f);
        countAnim = ValueAnimator.ofFloat(1f, 0f);
        countAnim.setDuration(ms);
        countAnim.setInterpolator(new LinearInterpolator());
        countAnim.addUpdateListener(a -> setCountScale((float) a.getAnimatedValue()));
        countAnim.start();
    }

    private void setCountScale(float v) {
        if (countBar != null) {
            countBar.setBackgroundColor(Theme.ACCENT2);
            countBar.setScaleX(v);
        }
        if (fullCountBar != null) {
            fullCountBar.setBackgroundColor(Theme.ACCENT2);
            fullCountBar.setScaleX(v);
        }
    }

    private void stopCountdown() {
        if (countAnim != null) {
            try { countAnim.cancel(); } catch (Throwable ignored) {}
            countAnim = null;
        }
        setCountScale(0f);
    }

    private int waveModeFor(int s) {
        if (s == 0 || s == 3) return WaveView.LISTEN;
        if (s == 1) return WaveView.THINK;
        if (s == 2) return WaveView.SPEAK;
        return WaveView.IDLE;
    }

    private void applyStateVisual(TextView tv, int s) {
        if (tv == null) return;
        String txt;
        int col;
        if (s == 0) {
            txt = "正在聆听"; col = Theme.ACCENT2;
        } else if (s == 1) {
            txt = "正在处理"; col = Theme.ACCENT;
        } else if (s == 2) {
            txt = "回答中"; col = Theme.ACCENT;
        } else {
            txt = "可继续追问 · 5 秒"; col = Theme.ACCENT2;
        }
        tv.animate().cancel();
        tv.setText(txt);
        tv.setTextColor(col);
        tv.setTranslationY(Theme.dp(this, 3));
        tv.setAlpha(0.35f);
        tv.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(new DecelerateInterpolator()).start();
    }

    private void setState(int s) {
        state = s;
        if (s == 1 || s == 2) stopCountdown();
        applyStateVisual(stateTv, s);
        applyStateVisual(fullStateTv, s);
        int wm = waveModeFor(s);
        wave.setMode(wm);
        if (fullWave != null) fullWave.setMode(wm);
        updateActionUi();
        // 波形随状态切换轻微弹一下，动效更明确
        if (wave != null && s != 1) {
            wave.animate().cancel();
            wave.setScaleX(0.9f);
            wave.setScaleY(0.9f);
            wave.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(new OvershootInterpolator(1.4f)).start();
        }
        if (fullWave != null && s != 1) {
            fullWave.animate().cancel();
            fullWave.setScaleX(0.94f);
            fullWave.animate().scaleX(1f).setDuration(220).setInterpolator(new OvershootInterpolator(1.2f)).start();
        }
    }

    // ---------------- 回答渲染 ----------------
    private void showAnswerCard() {
        if (answerShown) return;
        answerShown = true;
        answerScroll.setVisibility(View.VISIBLE);
        answerScroll.setAlpha(0f);
        answerScroll.setTranslationY(Theme.dp(this, 8));
        answerScroll.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(new DecelerateInterpolator()).start();
        if (fullscreen) {
            fullAnswerCard.setVisibility(View.VISIBLE);
            fullAnswerCard.setAlpha(0f);
            fullAnswerCard.setTranslationY(Theme.dp(this, 8));
            fullAnswerCard.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    private void updateAnswerView(boolean force) {
        String plain = Md.plain(answer.toString());
        lastAnswerPlain = plain;
        answerTv.setText(plain);
        int lineCount = 1;
        for (int i = 0; i < plain.length(); i++) if (plain.charAt(i) == '\n') lineCount++;
        boolean longText = plain.length() > 90 || lineCount > 3;
        toggleAnswerTv.setVisibility((longText || answerExpanded) ? View.VISIBLE : View.GONE);
        // 紧凑态自动滚到底部
        answerScroll.post(() -> answerScroll.fullScroll(View.FOCUS_DOWN));
        // 全屏态按节流刷新 Markdown
        long now = System.currentTimeMillis();
        if (force || now - fullRenderAt >= 120) {
            fullRenderAt = now;
            if (fullMd != null) fullMd.setMarkdown(answer.toString());
            if (fullScroll != null) fullScroll.post(() -> fullScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void setAnswerExpanded(boolean ex) {
        if (answerExpanded == ex) return;
        answerExpanded = ex;
        toggleAnswerTv.setText(ex ? "收起" : "展开");
        ViewGroup.LayoutParams lp = answerScroll.getLayoutParams();
        int from = lp.height > 0 ? lp.height : Theme.dpi(this, ANSWER_H_COLLAPSED);
        int to = Theme.dpi(this, ex ? ANSWER_H_EXPANDED : ANSWER_H_COLLAPSED);
        if (answerHeightAnim != null) answerHeightAnim.cancel();
        answerHeightAnim = ValueAnimator.ofInt(from, to);
        answerHeightAnim.setDuration(190);
        answerHeightAnim.setInterpolator(new DecelerateInterpolator());
        answerHeightAnim.addUpdateListener(a -> {
            ViewGroup.LayoutParams p = answerScroll.getLayoutParams();
            p.height = (int) a.getAnimatedValue();
            answerScroll.setLayoutParams(p);
        });
        answerHeightAnim.start();
        if (ex) answerScroll.post(() -> answerScroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---------------- 极简 TTS ----------------
    private void initTts() {
        try {
            tts = new TextToSpeech(getApplicationContext(), status -> ui.post(() -> {
                if (status != TextToSpeech.SUCCESS) {
                    ttsFailed = true;
                    ttsReady = false;
                    onTtsSettled();
                    return;
                }
                try {
                    int r = tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        ttsFailed = true;
                        ttsReady = false;
                        onTtsSettled();
                        return;
                    }
                    tts.setSpeechRate(1.06f);
                    tts.setPitch(1.0f);
                    ttsReady = true;
                    if (pendingTts != null) {
                        String p = pendingTts;
                        pendingTts = null;
                        speakNow(p);
                    }
                } catch (Throwable t) {
                    ttsFailed = true;
                    ttsReady = false;
                    onTtsSettled();
                }
            }));
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String utteranceId) {}
                @Override public void onDone(String utteranceId) { ui.post(WakeActivity.this::onTtsSettled); }
                @Override public void onError(String utteranceId) { ui.post(WakeActivity.this::onTtsSettled); }
            });
        } catch (Throwable t) {
            tts = null;
            ttsFailed = true;
            ttsReady = false;
        }
    }

    /** 把 Markdown 回答整理成适合朗读的极简文本：去格式 / 去链接 / 限长。 */
    private String ttsText(String full) {
        String plain = Md.plain(full == null ? "" : full);
        plain = plain.replaceAll("https?://\\S+", "链接")
                .replaceAll("[`*_#>|~]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (plain.isEmpty()) return "";
        if (plain.length() > TTS_MAX_CHARS) {
            int cut = TTS_MAX_CHARS;
            for (int i = TTS_MAX_CHARS - 1; i > TTS_MAX_CHARS / 2; i--) {
                char c = plain.charAt(i);
                if (c == '。' || c == '！' || c == '？' || c == '；' || c == '.' || c == '!' || c == '?' || c == ';') {
                    cut = i + 1;
                    break;
                }
            }
            plain = plain.substring(0, cut).trim() + "。更多内容请看屏幕。";
        }
        return plain;
    }

    private void speakOrFollowUp(String full) {
        final Runnable next = () -> {
            if (finished || isFinishing()) return;
            setState(3);
            beginListen(IDLE_FOLLOWUP, false, 320);
        };
        String say = ttsText(full);
        if (say.isEmpty() || ttsFailed || tts == null) {
            next.run();
            return;
        }
        afterSpeak = next;
        String speakHint = "正在朗读 · 点波形或回答可打断";
        hintTv.setText(speakHint);
        if (fullHintTv != null) fullHintTv.setText(speakHint);
        if (ttsReady) {
            speakNow(say);
        } else {
            // 引擎还在初始化：挂起等就绪，2.5 秒兜底直接进入追问
            pendingTts = say;
            ui.postDelayed(() -> {
                if (pendingTts != null) {
                    pendingTts = null;
                    onTtsSettled();
                }
            }, 2500);
        }
    }

    private void speakNow(String say) {
        if (say == null || say.isEmpty() || tts == null) {
            onTtsSettled();
            return;
        }
        try {
            ttsSpeaking = true;
            int r = tts.speak(say, TextToSpeech.QUEUE_FLUSH, null, "v486-" + System.nanoTime());
            if (r != TextToSpeech.SUCCESS) {
                ttsSpeaking = false;
                onTtsSettled();
                return;
            }
            // 回调兜底（个别引擎不回调 onDone）
            final long guard = Math.min(45000L, 3500L + say.length() * 260L);
            ui.postDelayed(() -> {
                if (ttsSpeaking) {
                    try { if (tts != null) tts.stop(); } catch (Throwable ignored) {}
                    onTtsSettled();
                }
            }, guard);
        } catch (Throwable t) {
            ttsSpeaking = false;
            onTtsSettled();
        }
    }

    private void onTtsSettled() {
        ttsSpeaking = false;
        pendingTts = null;
        Runnable r = afterSpeak;
        afterSpeak = null;
        if (r != null) r.run();
    }

    private void stopTts() {
        pendingTts = null;
        afterSpeak = null;
        ttsSpeaking = false;
        try { if (tts != null) tts.stop(); } catch (Throwable ignored) {}
    }

    // ---------------- 语音链路 ----------------
    private void beginListen(int idleMs, boolean withBeep, int delayMs) {
        final int myListen = ++listenSeq;
        closeSeq++;
        ui.postDelayed(() -> {
            if (finished || isFinishing() || myListen != listenSeq) return;
            stopMic();
            currentIdleMs = idleMs;
            stt = Stt.shared(this);
            if (stt == null) {
                showError("STT 模型不可用：" + Stt.lastError);
                return;
            }
            if (idleMs == IDLE_FIRST) {
                partialTv.setText("");
                if (fullPartialTv != null) fullPartialTv.setText("");
                answerTv.setTextColor(Theme.TXT);
                answer.setLength(0);
                steps.setLength(0);
                stepsTv.setVisibility(View.GONE);
                stepsShown = false;
                if (fullStepsTv != null) fullStepsTv.setVisibility(View.GONE);
                answerTv.setText("");
                answerScroll.setVisibility(View.GONE);
                if (fullAnswerCard != null) fullAnswerCard.setVisibility(View.GONE);
                answerShown = false;
                answerExpanded = false;
                toggleAnswerTv.setVisibility(View.GONE);
            } else {
                partialTv.setText("");
                if (fullPartialTv != null) fullPartialTv.setText("");
            }
            updateActionUi();
            setState(idleMs == IDLE_FOLLOWUP ? 3 : 0);
            String hint = idleMs == IDLE_FOLLOWUP ? "直接说下一句 · 5 秒无语音退出" : "说完停顿自动发送 · 8 秒无语音退出";
            hintTv.setText(hint);
            if (fullHintTv != null) fullHintTv.setText(hint);
            startCountdown(idleMs);
            mic = stt.listen(new Stt.Listener() {
                @Override
                public void onPartial(String text) {
                    ui.post(() -> {
                        if (finished || myListen != listenSeq) return;
                        partialTv.setText(text);
                        if (fullPartialTv != null) fullPartialTv.setText(text);
                        wave.pulse();
                        if (fullWave != null) fullWave.pulse();
                        if (state == 0 || state == 3) {
                            startCountdown(currentIdleMs);
                            updateActionUi();
                        }
                    });
                }

                @Override
                public void onEndpoint(String text) {
                    ui.post(() -> {
                        if (finished || myListen != listenSeq) return;
                        stopMic();
                        partialTv.setText(text);
                        if (fullPartialTv != null) fullPartialTv.setText(text);
                        send(text);
                    });
                }

                @Override
                public void onIdle() {
                    ui.post(() -> {
                        if (finished || myListen != listenSeq) return;
                        stopMic();
                        animateDismiss();
                    });
                }

                @Override
                public void onError(String msg) {
                    ui.post(() -> {
                        if (finished || myListen != listenSeq) return;
                        showError(msg);
                    });
                }
            }, idleMs);
            if (mic == null) showError("麦克风启动失败");
        }, delayMs);
    }

    private void stopMic() {
        Stt.MicSession m = mic;
        mic = null;
        if (m != null) {
            try { m.stop(); } catch (Throwable ignored) {}
        }
    }

    private void send(String q) {
        if (finished || isFinishing()) return;
        q = q.trim();
        if (q.isEmpty()) return;
        final String m = mode;
        final String key = "voice_" + m;
        if (sessionId == null) {
            String id = Store.prefs(this).getString(key, "");
            if (id == null || id.isEmpty()) {
                String prevCur = Store.curSession(this, m);
                id = Store.newSession(this, m, "work".equals(m) ? "语音任务" : "语音对话").id;
                Store.prefs(this).edit().putString(key, id).apply();
                if (prevCur != null && !prevCur.isEmpty()) Store.setCurSession(this, m, prevCur);
            }
            sessionId = id;
        }
        if (Chat.isActive(sessionId)) {
            // 同一语音会话上一条还在后台生成：避免并发写乱历史
            showError("上一条回答还在生成，请稍候");
            return;
        }
        closeSeq++;
        stopTts();
        stopMic();
        listenSeq++;
        stopCountdown();
        if (fullSuggest != null) fullSuggest.setVisibility(View.GONE);
        // 新一轮提问：清掉上一轮的回答/步骤，避免追问后新旧回答拼在一起
        answer.setLength(0);
        steps.setLength(0);
        stepsShown = false;
        answerShown = false;
        answerExpanded = false;
        answerTv.setTextColor(Theme.TXT);
        answerTv.setText("");
        stepsTv.setVisibility(View.GONE);
        toggleAnswerTv.setVisibility(View.GONE);
        answerScroll.setVisibility(View.GONE);
        if (fullStepsTv != null) fullStepsTv.setVisibility(View.GONE);
        if (fullAnswerCard != null) fullAnswerCard.setVisibility(View.GONE);
        if (fullMd != null) fullMd.setMarkdown("");
        String modelLabel = answerModelText();
        if (answerModelTv != null) answerModelTv.setText(modelLabel);
        if (fullModelTv != null) fullModelTv.setText(modelLabel);
        setState(1);
        partialTv.setText(q);
        if (fullPartialTv != null) fullPartialTv.setText(q);
        final int mySeq = ++taskSeq;
        task = Chat.send(this, m, sessionId, q, new Chat.Ui() {
            @Override
            public void onDelta(String piece) {
                ui.post(() -> {
                    if (finished || mySeq != taskSeq) return;
                    if (state != 2) setState(2);
                    showAnswerCard();
                    answer.append(piece);
                    updateAnswerView(false);
                });
            }

            @Override
            public void onTool(String name, String brief) {
            }

            @Override
            public void onStep(String text) {
                ui.post(() -> {
                    if (finished || mySeq != taskSeq) return;
                    String clean = text.replace("🔧 ", "").replace("✨ ", "");
                    steps.append("› ").append(clean).append("\n");
                    stepsTv.setText("› " + clean);
                    if (!stepsShown) {
                        stepsShown = true;
                        stepsTv.setVisibility(View.VISIBLE);
                        stepsTv.setAlpha(0f);
                        stepsTv.setTranslationY(Theme.dp(WakeActivity.this, 5));
                        stepsTv.animate().alpha(1f).translationY(0f).setDuration(180).setInterpolator(new DecelerateInterpolator()).start();
                    }
                    if (fullStepsTv != null) {
                        fullStepsTv.setVisibility(View.VISIBLE);
                        fullStepsTv.setText(steps.toString().trim());
                        if (fullScroll != null) fullScroll.post(() -> fullScroll.fullScroll(View.FOCUS_DOWN));
                    }
                });
            }

            @Override
            public boolean confirm(String title, String detail) {
                return askBlocking(title, detail);
            }

            @Override
            public boolean confirmCreate(JSONObject tool, String detail) {
                return askBlocking("收录自造工具「" + tool.optString("name") + "」？", detail);
            }

            @Override
            public void onDone(String fullText, String error) {
                ui.post(() -> {
                    if (finished || mySeq != taskSeq) return;
                    if (error != null && !error.isEmpty()) {
                        showAnswerCard();
                        String shown = answer.length() == 0 ? error : (answer + "\n\n" + error);
                        answerTv.setText(shown);
                        answerTv.setTextColor(Theme.DANGER);
                        toggleAnswerTv.setVisibility(View.GONE);
                        if (fullMd != null) fullMd.setMarkdown(shown);
                        if (fullModelTv != null) fullModelTv.setText("出错");
                        stopCountdown();
                        hintTv.setText("出错了，2.5 秒后退出");
                        if (fullHintTv != null) fullHintTv.setText("出错了，2.5 秒后退出");
                        updateActionUi();
                        scheduleClose(2500);
                        return;
                    }
                    updateAnswerView(true);
                    // 极简 TTS：朗读精简后的回答，读完再进入「可继续追问」并开始 5 秒倒计时
                    speakOrFollowUp(answer.length() > 0 ? answer.toString() : fullText);
                });
            }
        });
    }

    private boolean askBlocking(String title, String detail) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        synchronized (confirmLock) {
            confirmResult = false;
            confirmLatch = latch;
        }
        ui.post(() -> {
            if (finished || isFinishing() || latch.getCount() == 0) {
                latch.countDown();
                return;
            }
            try {
                AlertDialog ad = new AlertDialog.Builder(WakeActivity.this, Theme.dialogTheme())
                        .setTitle(title)
                        .setMessage(detail.replace("\\\"", "\"").replace("\\/", "/").replace("\\n", "\n"))
                        .setPositiveButton("确认执行", (d, w) -> {
                            ok.set(true);
                            confirmResult = true;
                            confirmDialog = null;
                            latch.countDown();
                        })
                        .setNegativeButton("取消", (d, w) -> {
                            confirmResult = false;
                            confirmDialog = null;
                            latch.countDown();
                        })
                        .setOnCancelListener(d -> {
                            confirmResult = false;
                            confirmDialog = null;
                            latch.countDown();
                        })
                        .create();
                confirmDialog = ad;
                ad.show();
                Theme.styleDialog(ad, WakeActivity.this);
                if (latch.getCount() == 0) {
                    try { ad.dismiss(); } catch (Throwable ignored) {}
                    if (confirmDialog == ad) confirmDialog = null;
                }
            } catch (Throwable t) {
                confirmDialog = null;
                latch.countDown();
            }
        });
        boolean timedOut = false;
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) timedOut = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            timedOut = true;
        }
        if (timedOut) ui.post(this::cancelPendingConfirm);
        synchronized (confirmLock) {
            if (confirmLatch == latch) {
                confirmLatch = null;
                confirmDialog = null;
            }
        }
        return ok.get();
    }

    /** 打断/取消任务时立即关闭阻塞中的确认框并解除后台等待。 */
    private void cancelPendingConfirm() {
        confirmResult = false;
        AlertDialog d = confirmDialog;
        confirmDialog = null;
        if (d != null) {
            try { if (d.isShowing()) d.dismiss(); } catch (Throwable ignored) {}
        }
        CountDownLatch l = confirmLatch;
        confirmLatch = null;
        if (l != null) l.countDown();
    }

    private void showError(String msg) {
        if (finished) return;
        stopCountdown();
        stateTv.animate().cancel();
        stateTv.setAlpha(1f);
        stateTv.setText(msg);
        stateTv.setTextColor(Theme.DANGER);
        if (fullStateTv != null) {
            fullStateTv.animate().cancel();
            fullStateTv.setAlpha(1f);
            fullStateTv.setText(msg);
            fullStateTv.setTextColor(Theme.DANGER);
        }
        wave.setMode(WaveView.IDLE);
        if (fullWave != null) fullWave.setMode(WaveView.IDLE);
        updateActionUi();
        scheduleClose(2200);
    }

    private void resetUi() {
        finished = false;
        dismissing = false;
        launchingApp = false;
        closeSeq++;
        listenSeq++;
        sessionId = null;
        ui.removeCallbacksAndMessages(null);
        stopCountdown();
        partialTv.setText("");
        if (fullPartialTv != null) fullPartialTv.setText("");
        answerTv.setTextColor(Theme.TXT);
        answer.setLength(0);
        steps.setLength(0);
        answerTv.setText("");
        stepsTv.setVisibility(View.GONE);
        stepsShown = false;
        answerShown = false;
        answerExpanded = false;
        toggleAnswerTv.setVisibility(View.GONE);
        answerScroll.setVisibility(View.GONE);
        if (fullStepsTv != null) fullStepsTv.setVisibility(View.GONE);
        if (fullAnswerCard != null) fullAnswerCard.setVisibility(View.GONE);
        if (fullMd != null) fullMd.setMarkdown("");
        if (fullSuggest != null) fullSuggest.setVisibility(View.VISIBLE);
        String hint = "说完停顿自动发送 · 8 秒无语音退出";
        hintTv.setText(hint);
        if (fullHintTv != null) fullHintTv.setText(hint);
        updateActionUi();
    }

    /** 打断当前朗读/思考/回答：立刻停声并进入聆听（可直接说下一句）。 */
    private void bargeIn() {
        if (finished || isFinishing() || dismissing || launchingApp) return;
        if (state == 0 || state == 3) return;
        closeSeq++;
        listenSeq++;
        boolean keepAnswer = state == 2 || ttsSpeaking || answer.length() > 0;
        stopTts();
        stopCountdown();
        cancelWork(); // 同时让旧请求的回调失效，避免取消后又被旧回答重新朗读
        partialTv.setText("");
        if (fullPartialTv != null) fullPartialTv.setText("");
        if (keepAnswer) {
            String hint = "已打断 · 直接说下一句";
            hintTv.setText(hint);
            if (fullHintTv != null) fullHintTv.setText(hint);
            setState(3);
            beginListen(IDLE_FOLLOWUP, false, 30);
        } else {
            partialTv.setText("");
            String hint = "已取消 · 请重新说";
            hintTv.setText(hint);
            if (fullHintTv != null) fullHintTv.setText(hint);
            setState(0);
            beginListen(IDLE_FIRST, false, 30);
        }
    }

    private void cancelWork() {
        taskSeq++;
        listenSeq++;
        stopMic();
        cancelPendingConfirm();
        if (task != null) {
            try { task.cancel(); } catch (Throwable ignored) {}
            task = null;
        }
    }

    private void animateDismiss() {
        if (launchingApp) return;
        if (dismissing || finished) {
            finish();
            return;
        }
        dismissing = true;
        stopTts();
        stopCountdown();
        wave.setMode(WaveView.IDLE);
        if (fullWave != null) fullWave.setMode(WaveView.IDLE);
        if (fullscreen && fullView != null) {
            float h = fullView.getHeight() > 0 ? fullView.getHeight() : Theme.dp(this, 600);
            fullView.animate().translationY(h * 0.12f).alpha(0f).setDuration(190)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator())
                    .withEndAction(this::finish).start();
            return;
        }
        float h = panel.getHeight() > 0 ? panel.getHeight() : Theme.dp(this, 200);
        panel.animate().translationY(h + Theme.dp(this, 28)).alpha(0.3f).setDuration(200)
                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(this::finish).start();
        dim.animate().alpha(0f).setDuration(180).start();
    }

    @Override
    public void onBackPressed() {
        if (launchingApp) return;
        if (fullscreen) collapseFullscreen();
        else animateDismiss();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!isFinishing()) finish();
    }

    @Override
    protected void onDestroy() {
        finished = true;
        closeSeq++;
        listenSeq++;
        cancelPendingConfirm();
        stopCountdown();
        stopTts();
        try { if (tts != null) tts.shutdown(); } catch (Throwable ignored) {}
        tts = null;
        if (answerHeightAnim != null) { try { answerHeightAnim.cancel(); } catch (Throwable ignored) {} }
        ui.removeCallbacksAndMessages(null);
        stopMic();
        if (!handoff) {
            cancelWork();
        } else {
            // 已交接给主界面：后台 Chat 请求继续跑完并落盘，不取消
            taskSeq++;
            task = null;
        }
        if (Store.kwsOn(this) && WakeKwsService.alive) Kws.paused = false;
        super.onDestroy();
    }

    // ---------------- 波形可视化（纯 Canvas，四态平滑起势） ----------------
    static class WaveView extends View {
        static final int IDLE = -1, LISTEN = 0, THINK = 1, SPEAK = 2;
        private final Paint barP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path wavePath = new android.graphics.Path();
        private int mode = LISTEN;
        private long t0 = System.currentTimeMillis();
        private long modeAt = System.currentTimeMillis();
        private float boost = 0f;

        WaveView(Context c) {
            super(c);
            barP.setStrokeCap(Paint.Cap.ROUND);
            barP.setStrokeWidth(Theme.dp(c, 2.4f));
            lineP.setStyle(Paint.Style.STROKE);
            lineP.setStrokeCap(Paint.Cap.ROUND);
            lineP.setStrokeJoin(Paint.Join.ROUND);
        }

        void setMode(int m) {
            if (mode != m) {
                mode = m;
                modeAt = System.currentTimeMillis();
            }
            t0 = System.currentTimeMillis();
            invalidate();
        }

        void pulse() {
            boost = 1f;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), cy = h / 2f;
            if (w <= 0 || h <= 0) return;
            long now = System.currentTimeMillis();
            float t = (now - t0) / 1000f;
            float in = Math.min(1f, (now - modeAt) / 200f);
            in = 1f - (1f - in) * (1f - in);
            if (boost > 0) boost = Math.max(0f, boost - 0.045f);
            Context ctx = getContext();
            float pad = Theme.dp(ctx, 3);
            boolean big = h > Theme.dp(ctx, 70f);
            float sc = big ? 1.8f : 1f;

            if (mode == THINK) {
                // 三个脉冲点 + 底部扫描细线
                float gap = Theme.dp(ctx, 13) * sc;
                for (int i = 0; i < 3; i++) {
                    float ph = (t * 1.9f + i * 0.3f) % 1f;
                    float sine = (float) Math.max(0, Math.sin(ph * Math.PI));
                    int a = (int) (55 + 200 * sine * in);
                    dotP.setColor(Theme.alpha(Theme.ACCENT, Math.min(1f, a / 255f)));
                    float r = Theme.dp(ctx, 2.6f + 1.3f * sine) * sc;
                    cv.drawCircle(w / 2f + (i - 1) * gap, cy - Theme.dp(ctx, 3) * sc, r, dotP);
                }
                float ty = Math.min(h - pad, cy + Theme.dp(ctx, Math.min(15, h * 0.34f)));
                float left = Theme.dp(ctx, 6) * sc, right = w - Theme.dp(ctx, 6) * sc;
                lineP.setStrokeWidth(Theme.dp(ctx, 1.6f) * sc);
                lineP.setColor(Theme.alpha(Theme.TXT_FAINT, 0.22f * in));
                cv.drawLine(left, ty, right, ty, lineP);
                float seg = Math.min(right - left, Theme.dp(ctx, 24) * sc);
                float span = Math.max(0f, right - left - seg);
                float ph = (t * 0.85f) % 1f;
                float k = ph < 0.5f ? ph * 2f : (1f - ph) * 2f;
                float sx = left + span * k;
                lineP.setColor(Theme.alpha(Theme.ACCENT, 0.88f * in));
                cv.drawLine(sx, ty, sx + seg, ty, lineP);
            } else if (mode == SPEAK) {
                // 双层正弦：宽而淡的包络 + 细而亮的行进线
                float amp = Math.min(Theme.dp(ctx, 10f) * sc, h * 0.28f) * in;
                float left = Theme.dp(ctx, 6) * sc, right = w - Theme.dp(ctx, 6) * sc;
                float step = Math.max(Theme.dp(ctx, 2.5f), (right - left) / 80f);
                wavePath.reset();
                boolean first = true;
                for (float x = left; x <= right; x += step) {
                    float u = (x - w / 2f) / Math.max(1f, (right - left) / 2f);
                    float env = (float) Math.cos(Math.max(-1f, Math.min(1f, u)) * Math.PI / 2);
                    float y = cy + (float) Math.sin(x * 0.05f - t * 5.2f) * amp * env;
                    if (first) { wavePath.moveTo(x, y); first = false; } else wavePath.lineTo(x, y);
                }
                lineP.setColor(Theme.alpha(Theme.ACCENT, 0.20f * in));
                lineP.setStrokeWidth(Theme.dp(ctx, 3.6f) * sc);
                cv.drawPath(wavePath, lineP);
                lineP.setColor(Theme.alpha(Theme.ACCENT, 0.95f * in));
                lineP.setStrokeWidth(Theme.dp(ctx, 1.6f) * sc);
                cv.drawPath(wavePath, lineP);
            } else if (mode == LISTEN) {
                // 竖条音量柱：数量随宽度自适应，中心高两侧低，带呼吸与语音脉冲
                float total = w - Theme.dp(ctx, 10);
                int n = Math.max(7, Math.min(27, Math.round(total / Theme.dp(ctx, big ? 7.4f : 4.4f))));
                float gap = total / n;
                float maxH = big ? Theme.dp(ctx, 46f) : Math.min(Theme.dp(ctx, 18f), h * 0.62f);
                barP.setStrokeWidth(Theme.dp(ctx, big ? 4.2f : 2.4f));
                for (int i = 0; i < n; i++) {
                    float u = (i - (n - 1) / 2f) / Math.max(1f, (n - 1) / 2f);
                    float env = (float) Math.cos(u * Math.PI / 2);
                    float wave1 = (float) Math.sin(t * 3.1f + i * 0.55f);
                    float wave2 = (float) Math.sin(t * 5.2f - i * 0.31f);
                    float base = Theme.dp(ctx, 2.4f);
                    float hgt = base + maxH * env * in * Math.max(0.10f, 0.34f + 0.42f * wave1 + 0.24f * wave2) * (0.9f + 0.25f * boost);
                    float x = Theme.dp(ctx, 5) + gap * i + gap / 2f;
                    barP.setColor(Theme.alpha(Theme.ACCENT2, Math.min(1f, (0.26f + 0.55f * env) * (0.45f + 0.55f * in))));
                    cv.drawLine(x, cy - hgt / 2f, x, cy + hgt / 2f, barP);
                }
            } else {
                float pulse = 0.65f + 0.25f * (float) Math.sin(t * 5f);
                dotP.setColor(Theme.alpha(Theme.DANGER, pulse * in));
                cv.drawCircle(w / 2f, cy, Theme.dp(ctx, 3.2f) * sc, dotP);
            }
            if (isAttachedToWindow()) postInvalidateOnAnimation();
        }
    }
}