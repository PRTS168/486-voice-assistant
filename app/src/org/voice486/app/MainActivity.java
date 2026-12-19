package org.voice486.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 486 v1.0 主界面：工具感 / 亮暗双主题 / 单色矢量图标 / 无表情符号。
 * 信息架构：
 *   主界面  顶栏（品牌 + 模型切换入口 + 会话 + 设置）· 模式分段（聊天/工作）· 权限条（基础/敏感/Root + 人工/自动审核）· 消息流 · 输入栏
 *   设置    分组列表：对话（人设/模型/记忆）· 语音（唤醒与识别）· 工具与权限（权限与审核/审核记录/我的工具）· 系统（高级维护/关于）
 */
public class MainActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root, host;
    private LinearLayout chatScreen, msgList;
    private ScrollView msgScroll;
    private EditText input;
    private View sendBtn;
    private Icons.IconView sendIcon;
    private LinearLayout modeChatTab, modeWorkTab;
    private Icons.IconView chatIcon, workIcon;
    private TextView subTv;
    // 主页权限条（v0.4）
    private LinearLayout[] permTabs = new LinearLayout[3];
    private Icons.IconView[] permTabIcons = new Icons.IconView[3];
    private TextView[] permTabTxts = new TextView[3];
    private LinearLayout approvalSeg;
    private LinearLayout apprHuman, apprAuto;
    private Icons.IconView apprHumanIcon, apprAutoIcon;
    private TextView apprHumanTxt, apprAutoTxt, permDescTv;
    private LinearLayout emptyView;
    private boolean busy = false;
    private Chat.Task task;
    private int mainTaskSeq = 0;
    private String mode = "chat";
    private String sessionId = "";
    private String lastRenderedSession = "";
    private Md.MdView streamMd;
    private LinearLayout streamRow;
    private StringBuilder streamSb = new StringBuilder();
    private long streamRenderAt = 0;
    private boolean restoringAll = false;
    private TextView restoreSubTv;
    private String currentPage = "";
    private final java.util.ArrayList<View> pageStack = new java.util.ArrayList<>();
    private boolean guideShown = false;
    private EditText pageInput;
    private final java.util.ArrayList<String> pageKeys = new java.util.ArrayList<>();
    private int pendingWorkLevel = -1;
    private boolean pendingWorkMode = false;
    // 当前阻塞中的确认弹窗（停止任务时可立即取消）
    private AlertDialog confirmDialog;
    private java.util.concurrent.CountDownLatch confirmLatch;
    private volatile boolean confirmResult = false;
    private final Object confirmLock = new Object();
    // 语音半窗「全屏」交接：后台生成完成后自动刷新当前会话
    private final Runnable handoffPoll = new Runnable() {
        @Override
        public void run() {
            String sid = handoffSession;
            if (sid == null || sid.isEmpty() || isFinishing() || isDestroyed()) return;
            if (!sid.equals(sessionId)) { handoffSession = ""; return; }
            boolean active = Chat.isActive(sid);
            int n = Store.msgs(MainActivity.this, sid).length();
            if (n != handoffCount) {
                handoffCount = n;
                if (!busy && pageStack.isEmpty()) {
                    renderMsgs();
                    scrollBottomForce();
                }
            }
            if (active) ui.postDelayed(this, 650);
            else {
                handoffSession = "";
                if (!busy && pageStack.isEmpty()) {
                    renderMsgs();
                    scrollBottomForce();
                }
                updateStatus();
            }
        }
    };
    private String handoffSession = "";
    private int handoffCount = -1;
    // 多模态附件（图片 / 视频抽帧）
    private static final int REQ_PICK_IMAGE = 5101;
    private static final int REQ_PICK_VIDEO = 5102;
    private View attachTrayWrap;
    private LinearLayout attachTray;
    private JSONArray pendingAttachments = new JSONArray();
    private boolean mediaBusy = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Theme.styleWindow(this);
        buildRoot();
        mode = Store.mode(this);
        openMode(mode, true);
        askPermissions();
        startKwsIfNeeded();
        ui.postDelayed(this::onResumeRefresh, 300);
        if (!Store.prefs(this).getBoolean("guide_done", false)) ui.postDelayed(this::showGuide, 500);
        handleDebugIntent(getIntent());
        applyWakeOpenIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDebugIntent(intent);
        applyWakeOpenIntent(intent);
    }

    /**
     * 语音半窗「全屏」或悬浮球点击：进入 486 工作应用全屏会话。
     * - 支持带 open_mode / open_session：直接把刚才的语音会话说成当前会话；
     * - 收起设置等子页，回到聊天/工作主界面，轻微上移淡入作为过渡。
     */
    private void applyWakeOpenIntent(Intent intent) {
        if (intent == null) return;
        boolean openFull = intent.getBooleanExtra("open_full", false);
        String wantMode = intent.getStringExtra("open_mode");
        String sid = intent.getStringExtra("open_session");
        if (!openFull && (sid == null || sid.isEmpty())) return;
        try {
            String targetMode = (wantMode != null && ("chat".equals(wantMode) || "work".equals(wantMode))) ? wantMode : mode;
            boolean sessionIsOurs = false;
            if (sid != null && !sid.isEmpty()) {
                for (Store.Session s : Store.sessions(this, targetMode)) {
                    if (s.id.equals(sid)) { sessionIsOurs = true; break; }
                }
            }
            // 主界面正在跑任务时，不允许把会话切走（避免回调写错会话/界面错乱）
            if (busy && (!targetMode.equals(mode) || (sessionIsOurs && !sid.equals(sessionId)))) {
                toast("当前任务运行中，先停止再切换会话");
                return;
            }
            boolean modeChanged = false;
            if (!targetMode.equals(mode)) {
                if (!"work".equals(targetMode) || Overlay.hasOverlayPermission(this)) {
                    if ("chat".equals(targetMode) && Store.permLevel(this) > 0) {
                        Store.setPermLevel(this, 0);
                        Store.audit(this, "sys", "聊天模式自动回到基础权限");
                    }
                    mode = targetMode;
                    Store.setMode(this, targetMode);
                    modeChanged = true;
                }
            }
            boolean sessionChanged = false;
            if (sessionIsOurs) {
                String cur = Store.curSession(this, mode);
                if (cur == null || !cur.equals(sid)) {
                    Store.setCurSession(this, mode, sid);
                    sessionChanged = true;
                }
            }
            sessionId = Store.curSession(this, mode);
            if (sessionId == null) sessionId = "";
            updateModeTabs();
            boolean hadPage = !pageStack.isEmpty();
            if (hadPage) backToHome();
            else if (!busy && (modeChanged || sessionChanged)) renderMsgs();
            hideKb();
            // 过渡动效：内容轻微上移 + 淡入
            chatScreen.animate().cancel();
            chatScreen.setAlpha(0.86f);
            chatScreen.setTranslationY(Theme.dp(this, 14));
            chatScreen.animate().alpha(1f).translationY(0f).setDuration(240)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            scrollBottomForce();
            // 语音半窗「全屏」时如果回答还在后台生成：轮询到完成自动刷新，不打断生成
            if (intent.getBooleanExtra("handoff", false) && "chat".equals(mode) && sid != null && sid.equals(sessionId)) {
                handoffSession = sid;
                handoffCount = Store.msgs(this, sid).length();
                ui.removeCallbacks(handoffPoll);
                if (Chat.isActive(sid)) {
                    toast("回答在后台继续生成，完成后自动刷新");
                    ui.postDelayed(handoffPoll, 450);
                } else {
                    ui.postDelayed(handoffPoll, 300);
                }
            }
            updateStatus();
        } catch (Throwable ignored) {
        }
    }

    /** 调试：am start -n org.voice486.app/.MainActivity --ez kws_selftest true / --es kws_feed 1 */
    private void handleDebugIntent(Intent in) {
        if (in == null) return;
        String testOpen = in.getStringExtra("test_open_app");
        if (testOpen != null) {
            // 调试：adb ... --es test_open_app 微信，验证 open_app 不经过大模型也能工作
            ui.postDelayed(() -> {
                try {
                    JSONObject a = new JSONObject();
                    a.put("name", testOpen);
                    Tools.Out r = Tools.exec(getApplicationContext(), "open_app", a);
                    toast("open_app：" + r.text);
                    Store.audit(getApplicationContext(), "tool", "debug open_app " + testOpen + " → " + r.text);
                } catch (Throwable t) {
                    toast("open_app 调试出错：" + t);
                }
            }, 700);
            return;
        }
        String feed = in.getStringExtra("kws_feed");
        if (feed != null) {
            String path = ("1".equals(feed)) ? new java.io.File(new java.io.File(getExternalFilesDir(null), "kws"), "test_wake16.wav").getAbsolutePath() : feed;
            Store.prefs(this).edit().putString("kws_feed", path).apply();
            startKwsIfNeeded();
            toast("KWS 文件自检已触发");
            return;
        }
        if (!in.getBooleanExtra("kws_selftest", false)) return;
        final java.io.File f = new java.io.File(new java.io.File(getExternalFilesDir(null), "kws"), "test_wake.mp3");
        if (!f.exists()) {
            toast("缺少测试音频 kws/test_wake.mp3");
            return;
        }
        toast("KWS 自检：3.5 秒后播放测试唤醒词");
        ui.postDelayed(() -> {
            try {
                Kws.paused = false;
                android.media.MediaPlayer mp = new android.media.MediaPlayer();
                mp.setDataSource(f.getAbsolutePath());
                mp.setVolume(1f, 1f);
                mp.prepare();
                mp.start();
            } catch (Throwable t) {
                toast("播放失败：" + t);
            }
        }, 3500);
    }

    private void buildRoot() {
        root = new FrameLayout(this);
        Theme.BackgroundView bg = new Theme.BackgroundView(this);
        root.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        host = new FrameLayout(this);
        host.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
            @Override public void onChildViewAdded(View parent, View child) { syncPageAccessibility(); }
            @Override public void onChildViewRemoved(View parent, View child) { syncPageAccessibility(); }
        });
        root.addView(host, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        chatScreen = buildChatScreen();
        host.addView(chatScreen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    // =====================================================================
    // 主界面
    // =====================================================================
    private LinearLayout buildChatScreen() {
        LinearLayout col = Theme.col(this);
        col.setBackgroundColor(Color.TRANSPARENT);

        // ---- 顶栏 ----
        LinearLayout top = Theme.row(this);
        top.setPadding(Theme.dpi(this, 18), Theme.dpi(this, 46), Theme.dpi(this, 14), Theme.dpi(this, 6));
        TextView logo = Theme.tvBold(this, "486", 22, Theme.TXT);
        logo.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        logo.setLetterSpacing(-0.01f);
        top.addView(logo);

        // 模型快捷切换入口
        LinearLayout modelPill = Theme.row(this);
        modelPill.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 8)));
        modelPill.setPadding(Theme.dpi(this, 8), Theme.dpi(this, 5), Theme.dpi(this, 6), Theme.dpi(this, 5));
        subTv = Theme.mono(this, Store.model(this), 10.5f, Theme.TXT_DIM);
        modelPill.addView(subTv);
        modelPill.addView(Theme.hspace(this, 4));
        modelPill.addView(Icons.view(this, Icons.CHEVRON, 12, Theme.TXT_FAINT));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.leftMargin = Theme.dpi(this, 10);
        top.addView(modelPill, mp);
        Theme.pressAnim(modelPill);
        modelPill.setOnClickListener(v -> openPage("model"));

        View sp = new View(this);
        top.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        View historyBtn = Theme.iconButton(this, Icons.HISTORY, Theme.TXT_DIM, v -> openDrawer());
        top.addView(historyBtn);
        View gBtn = new View(this); gBtn.setLayoutParams(new LinearLayout.LayoutParams(Theme.dpi(this, 8), 1)); top.addView(gBtn);
        View setBtn = Theme.iconButton(this, Icons.SETTINGS, Theme.TXT_DIM, v -> openPage("settings"));
        top.addView(setBtn);
        col.addView(top);

        // ---- 模式分段 ----
        LinearLayout segRow = Theme.row(this);
        segRow.setPadding(Theme.dpi(this, 18), Theme.dpi(this, 10), Theme.dpi(this, 18), Theme.dpi(this, 6));

        LinearLayout seg = Theme.row(this);
        seg.setBackground(Theme.roundStroke(Theme.INSET, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 10)));
        seg.setPadding(Theme.dpi(this, 3), Theme.dpi(this, 3), Theme.dpi(this, 3), Theme.dpi(this, 3));

        modeChatTab = Theme.row(this);
        modeChatTab.setGravity(Gravity.CENTER);
        modeChatTab.setLayoutParams(new LinearLayout.LayoutParams(0, Theme.dpi(this, 34), 1f));
        chatIcon = (Icons.IconView) Icons.view(this, Icons.CHAT, 15, Theme.TXT_FAINT);
        modeChatTab.addView(chatIcon);
        modeChatTab.addView(Theme.hspace(this, 6));
        TextView chatTxt = Theme.tvBold(this, "聊天", 13, Theme.TXT_DIM);
        chatTxt.setTag("text");
        modeChatTab.addView(chatTxt);
        modeChatTab.setOnClickListener(v -> switchMode("chat"));
        Theme.pressAnim(modeChatTab);
        seg.addView(modeChatTab);

        modeWorkTab = Theme.row(this);
        modeWorkTab.setGravity(Gravity.CENTER);
        modeWorkTab.setLayoutParams(new LinearLayout.LayoutParams(0, Theme.dpi(this, 34), 1f));
        workIcon = (Icons.IconView) Icons.view(this, Icons.TERMINAL, 15, Theme.TXT_FAINT);
        modeWorkTab.addView(workIcon);
        modeWorkTab.addView(Theme.hspace(this, 6));
        TextView workTxt = Theme.tvBold(this, "工作", 13, Theme.TXT_DIM);
        workTxt.setTag("text");
        modeWorkTab.addView(workTxt);
        modeWorkTab.setOnClickListener(v -> switchMode("work"));
        Theme.pressAnim(modeWorkTab);
        seg.addView(modeWorkTab);

        segRow.addView(seg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(segRow);

        // ---- 权限条（主页直接切换：基础/敏感/Root + 人工/自动审核） ----
        col.addView(buildPermPanel());

        // ---- 消息区 ----
        msgScroll = new ScrollView(this);
        msgScroll.setClipToPadding(false);
        msgScroll.setVerticalScrollBarEnabled(false);
        msgScroll.setPadding(0, Theme.dpi(this, 4), 0, Theme.dpi(this, 4));
        msgList = Theme.col(this);
        msgList.setPadding(Theme.dpi(this, 16), 0, Theme.dpi(this, 16), 0);
        msgScroll.addView(msgList);
        col.addView(msgScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- 输入栏（统一胶囊容器：语音 / 多行输入 / 发送·停止合一） ----
        LinearLayout bar = Theme.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 22)));
        bar.setPadding(Theme.dpi(this, 6), Theme.dpi(this, 6), Theme.dpi(this, 6), Theme.dpi(this, 6));
        bar.setElevation(Theme.dp(this, 3));
        LinearLayout.LayoutParams barp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barp.leftMargin = Theme.dpi(this, 12); barp.rightMargin = Theme.dpi(this, 12); barp.bottomMargin = Theme.dpi(this, 16);
        bar.setLayoutParams(barp);

        // 麦克风入口：在 486 内直接进入全屏语音对话，返回时自动收成半窗浮卡
        FrameLayout micBtn = new FrameLayout(this);
        micBtn.setBackground(Theme.roundStroke(Theme.alpha(Theme.ACCENT, 0.10f), Theme.alpha(Theme.ACCENT, 0.26f), Theme.dpi(this, 1), Theme.dp(this, 20)));
        micBtn.setClickable(true);
        View micIcon = Icons.view(this, Icons.MIC, 19, Theme.ACCENT);
        FrameLayout.LayoutParams mip = new FrameLayout.LayoutParams(Theme.dpi(this, 19), Theme.dpi(this, 19));
        mip.gravity = Gravity.CENTER;
        micBtn.addView(micIcon, mip);
        Theme.pressAnim(micBtn);
        micBtn.setOnClickListener(v -> {
            if (busy) { toast("当前任务进行中，先停止再语音输入"); return; }
            try {
                startActivity(new Intent(this, WakeActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("src", "mic")
                        .putExtra("full", true));
            } catch (Throwable ignored) {
            }
        });
        bar.addView(micBtn, new LinearLayout.LayoutParams(Theme.dpi(this, 40), Theme.dpi(this, 40)));

        // 附件入口：选择图片或视频（视频本地抽帧后作为多模态图片块发送）
        FrameLayout attBtn = new FrameLayout(this);
        attBtn.setBackground(Theme.roundStroke(Theme.alpha(Theme.TXT, 0.05f), Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 20)));
        attBtn.setClickable(true);
        attBtn.setContentDescription("添加图片或视频");
        View attIcon = Icons.view(this, Icons.PLUS, 18, Theme.TXT_DIM);
        FrameLayout.LayoutParams aip = new FrameLayout.LayoutParams(Theme.dpi(this, 18), Theme.dpi(this, 18));
        aip.gravity = Gravity.CENTER;
        attBtn.addView(attIcon, aip);
        Theme.pressAnim(attBtn);
        attBtn.setOnClickListener(v -> showAttachMenu());
        LinearLayout.LayoutParams attp = new LinearLayout.LayoutParams(Theme.dpi(this, 36), Theme.dpi(this, 36));
        attp.leftMargin = Theme.dpi(this, 4);
        attp.rightMargin = Theme.dpi(this, 4);
        bar.addView(attBtn, attp);

        // 输入框容器：随内容增长到 4 行
        FrameLayout inputWrap = new FrameLayout(this);
        inputWrap.setPadding(Theme.dpi(this, 10), 0, Theme.dpi(this, 6), 0);
        LinearLayout.LayoutParams iwp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        iwp.leftMargin = Theme.dpi(this, 2); iwp.rightMargin = Theme.dpi(this, 4);
        inputWrap.setMinimumHeight(Theme.dpi(this, 40));
        input = new EditText(this);
        input.setHint("发消息…");
        input.setHintTextColor(Theme.TXT_FAINT);
        input.setTextColor(Theme.TXT);
        input.setTextSize(15);
        input.setBackground(null);
        input.setPadding(0, 0, 0, 0);
        input.setMaxLines(4);
        input.setMinLines(1);
        input.setSingleLine(false);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setOnEditorActionListener((v, actionId, e) -> {
            sendFromInput();
            return true;
        });
        FrameLayout.LayoutParams inlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inlp.gravity = Gravity.CENTER_VERTICAL;
        inlp.topMargin = Theme.dpi(this, 9);
        inlp.bottomMargin = Theme.dpi(this, 9);
        inputWrap.addView(input, inlp);
        bar.addView(inputWrap, iwp);

        // 发送 / 停止 合一按钮
        FrameLayout sendWrap = new FrameLayout(this);
        sendWrap.setBackground(Theme.roundStroke(Theme.ACCENT, 0, 0, Theme.dp(this, 20)));
        sendWrap.setClickable(true);
        sendIcon = (Icons.IconView) Icons.view(this, Icons.SEND, 18, Color.WHITE);
        FrameLayout.LayoutParams sip = new FrameLayout.LayoutParams(Theme.dpi(this, 18), Theme.dpi(this, 18));
        sip.gravity = Gravity.CENTER;
        sendWrap.addView(sendIcon, sip);
        Theme.pressAnim(sendWrap);
        sendWrap.setOnClickListener(v -> {
            if (busy) stopTask();
            else sendFromInput();
        });
        sendBtn = sendWrap;
        bar.addView(sendBtn, new LinearLayout.LayoutParams(Theme.dpi(this, 40), Theme.dpi(this, 40)));

        // 待发送附件条（位于输入栏上方，可横向滚动）
        HorizontalScrollView attScroll = new HorizontalScrollView(this);
        attScroll.setHorizontalScrollBarEnabled(false);
        attachTray = Theme.row(this);
        attachTray.setGravity(Gravity.CENTER_VERTICAL);
        attScroll.addView(attachTray);
        attScroll.setVisibility(View.GONE);
        attachTrayWrap = attScroll;
        LinearLayout.LayoutParams atp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        atp.leftMargin = Theme.dpi(this, 16);
        atp.rightMargin = Theme.dpi(this, 16);
        atp.bottomMargin = Theme.dpi(this, 6);
        col.addView(attScroll, atp);

        col.addView(bar);
        updateSendButton();
        return col;
    }

    // =====================================================================
    // 多模态附件：选择 / 本地处理 / 待发送条
    // =====================================================================
    private void showAttachMenu() {
        if (busy) { toast("当前任务进行中，先停止再添加附件"); return; }
        if (mediaBusy) { toast("附件还在处理中，请稍候…"); return; }
        if (sessionId != null && Chat.isActive(sessionId)) { toast("后台还在生成上一条回答，请稍候…"); return; }
        final String[] items = {"选择图片", "选择视频"};
        AlertDialog ad = new AlertDialog.Builder(this, Theme.dialogTheme())
                .setTitle("添加附件")
                .setItems(items, (d, w) -> pickMedia(w == 1))
                .create();
        ad.show();
        tintDialog(ad);
    }

    private void pickMedia(boolean video) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(video ? "video/*" : "image/*");
        try {
            startActivityForResult(i, video ? REQ_PICK_VIDEO : REQ_PICK_IMAGE);
        } catch (Throwable t) {
            toast("无法打开系统选择器：" + String.valueOf(t.getMessage()));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode != REQ_PICK_IMAGE && requestCode != REQ_PICK_VIDEO) return;
        final Uri uri = data.getData();
        final boolean video = requestCode == REQ_PICK_VIDEO;
        if (mediaBusy) { toast("附件还在处理中，请稍候…"); return; }
        mediaBusy = true;
        final Context appCtx = getApplicationContext();
        new Thread(() -> {
            try {
                final JSONArray arr = video ? Media.makeVideoFrames(appCtx, uri) : new JSONArray().put(Media.makeImage(appCtx, uri));
                ui.post(() -> {
                    mediaBusy = false;
                    if (isFinishing() || isDestroyed()) return;
                    try {
                        for (int i = 0; i < arr.length(); i++) pendingAttachments.put(arr.opt(i));
                    } catch (Throwable ignored) {
                    }
                    refreshAttachTray();
                    toast(video ? ("已添加视频 · " + arr.length() + " 帧画面") : "已添加图片");
                });
            } catch (final Throwable t) {
                ui.post(() -> {
                    mediaBusy = false;
                    toast((video ? "视频处理失败：" : "图片处理失败：") + String.valueOf(t.getMessage()));
                });
            }
        }, "attach-" + System.nanoTime()).start();
    }

    private void refreshAttachTray() {
        if (attachTray == null || attachTrayWrap == null) return;
        attachTray.removeAllViews();
        if (pendingAttachments.length() == 0) {
            attachTrayWrap.setVisibility(View.GONE);
            return;
        }
        attachTrayWrap.setVisibility(View.VISIBLE);
        java.util.ArrayList<String> seenVideo = new java.util.ArrayList<>();
        for (int i = 0; i < pendingAttachments.length(); i++) {
            JSONObject o = pendingAttachments.optJSONObject(i);
            if (o == null) continue;
            String type = o.optString("type");
            if ("video_frame".equals(type)) {
                final String vid = o.optString("videoId");
                if (vid.isEmpty() || seenVideo.contains(vid)) continue;
                seenVideo.add(vid);
                int count = 0;
                for (int j = 0; j < pendingAttachments.length(); j++) {
                    JSONObject q = pendingAttachments.optJSONObject(j);
                    if (q != null && vid.equals(q.optString("videoId"))) count++;
                }
                String vname = o.optString("name", "视频");
                if (vname.length() > 16) vname = vname.substring(0, 14) + "…";
                String label = "[视频] " + vname + " · "
                        + Media.fmtDuration(o.optLong("duration", 0)) + " · " + count + " 帧";
                addAttachChip(label, () -> removeAttachmentGroup("videoId", vid));
            } else if ("image".equals(type)) {
                final String rel = o.optString("path", "");
                String iname = o.optString("name", "图片");
                if (iname.length() > 16) iname = iname.substring(0, 14) + "…";
                addAttachChip("[图片] " + iname, () -> removeAttachmentGroup("path", rel));
            }
        }
    }

    private void addAttachChip(String label, Runnable onRemove) {
        LinearLayout chip = Theme.row(this);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setBackground(Theme.roundStroke(Theme.SURFACE2, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 10)));
        chip.setPadding(Theme.dpi(this, 10), Theme.dpi(this, 5), Theme.dpi(this, 4), Theme.dpi(this, 5));
        TextView tv = Theme.tv(this, label, 11.5f, Theme.TXT_DIM);
        chip.addView(tv);
        TextView rm = Theme.tvBold(this, "移除", 10.5f, Theme.TXT_FAINT);
        rm.setPadding(Theme.dpi(this, 8), Theme.dpi(this, 3), Theme.dpi(this, 8), Theme.dpi(this, 3));
        rm.setBackground(Theme.roundStroke(Theme.alpha(Theme.TXT, 0.05f), 0, 0, Theme.dp(this, 7)));
        rm.setClickable(true);
        rm.setOnClickListener(v -> onRemove.run());
        chip.addView(rm);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Theme.dpi(this, 6);
        attachTray.addView(chip, lp);
    }

    private void removeAttachmentGroup(String field, String value) {
        JSONArray next = new JSONArray();
        for (int i = 0; i < pendingAttachments.length(); i++) {
            JSONObject o = pendingAttachments.optJSONObject(i);
            if (o == null) continue;
            if (value != null && value.equals(o.optString(field, ""))) continue;
            next.put(o);
        }
        pendingAttachments = next;
        refreshAttachTray();
    }

    private void clearPendingAttachments() {
        if (pendingAttachments == null || pendingAttachments.length() == 0) return;
        pendingAttachments = new JSONArray();
        refreshAttachTray();
    }

    // =====================================================================
    // 主页权限条（v0.4：基础 / 敏感 / Root + 人工 / 自动审核）
    // =====================================================================
    private LinearLayout buildPermPanel() {
        LinearLayout card = Theme.col(this);
        card.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 12)));
        card.setPadding(Theme.dpi(this, 12), Theme.dpi(this, 8), Theme.dpi(this, 12), Theme.dpi(this, 8));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = Theme.dpi(this, 16); plp.rightMargin = Theme.dpi(this, 16); plp.bottomMargin = Theme.dpi(this, 6);
        card.setLayoutParams(plp);

        LinearLayout r1 = Theme.row(this);
        TextView lb = Theme.tv(this, "权限", 11, Theme.TXT_FAINT);
        lb.setTypeface(Theme.MED);
        LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(Theme.dpi(this, 30), ViewGroup.LayoutParams.WRAP_CONTENT);
        r1.addView(lb, lbp);

        LinearLayout seg = Theme.row(this);
        seg.setBackground(Theme.roundStroke(Theme.INSET, Theme.BORDER_SOFT, Theme.dpi(this, 1), Theme.dp(this, 9)));
        seg.setPadding(Theme.dpi(this, 2), Theme.dpi(this, 2), Theme.dpi(this, 2), Theme.dpi(this, 2));
        int[] icons = {Icons.CHECK, Icons.SHIELD, Icons.KEY};
        String[] names = {"基础", "敏感", "Root"};
        for (int i = 0; i < 3; i++) {
            final int lvl = i;
            LinearLayout tab = Theme.row(this);
            tab.setGravity(Gravity.CENTER);
            tab.setLayoutParams(new LinearLayout.LayoutParams(0, Theme.dpi(this, 30), 1f));
            Icons.IconView ic = (Icons.IconView) Icons.view(this, icons[i], 13, Theme.TXT_FAINT);
            permTabIcons[i] = ic;
            tab.addView(ic);
            tab.addView(Theme.hspace(this, 5));
            TextView t = Theme.tvBold(this, names[i], 12, Theme.TXT_DIM);
            t.setTag("text");
            permTabTxts[i] = t;
            tab.addView(t);
            tab.setOnClickListener(v -> onPermTabClick(lvl));
            Theme.pressAnim(tab);
            permTabs[i] = tab;
            seg.addView(tab);
        }
        r1.addView(seg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(r1);

        LinearLayout r2 = Theme.row(this);
        LinearLayout.LayoutParams r2p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2p.topMargin = Theme.dpi(this, 6);
        permDescTv = Theme.tv(this, "", 11, Theme.TXT_DIM);
        permDescTv.setSingleLine(true);
        permDescTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r2.addView(permDescTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        approvalSeg = Theme.row(this);
        approvalSeg.setBackground(Theme.roundStroke(Theme.INSET, Theme.BORDER_SOFT, Theme.dpi(this, 1), Theme.dp(this, 8)));
        approvalSeg.setPadding(Theme.dpi(this, 2), Theme.dpi(this, 2), Theme.dpi(this, 2), Theme.dpi(this, 2));

        apprHuman = Theme.row(this);
        apprHuman.setGravity(Gravity.CENTER);
        apprHuman.setPadding(Theme.dpi(this, 7), Theme.dpi(this, 4), Theme.dpi(this, 8), Theme.dpi(this, 4));
        apprHumanIcon = (Icons.IconView) Icons.view(this, Icons.USER, 12, Theme.TXT_FAINT);
        apprHuman.addView(apprHumanIcon);
        apprHuman.addView(Theme.hspace(this, 4));
        apprHumanTxt = Theme.tvBold(this, "人工", 11, Theme.TXT_DIM);
        apprHuman.addView(apprHumanTxt);
        apprHuman.setOnClickListener(v -> setAutoReviewMode(false));
        Theme.pressAnim(apprHuman);
        approvalSeg.addView(apprHuman);

        apprAuto = Theme.row(this);
        apprAuto.setGravity(Gravity.CENTER);
        apprAuto.setPadding(Theme.dpi(this, 7), Theme.dpi(this, 4), Theme.dpi(this, 8), Theme.dpi(this, 4));
        apprAutoIcon = (Icons.IconView) Icons.view(this, Icons.ROBOT, 12, Theme.TXT_FAINT);
        apprAuto.addView(apprAutoIcon);
        apprAuto.addView(Theme.hspace(this, 4));
        apprAutoTxt = Theme.tvBold(this, "自动审核", 11, Theme.TXT_DIM);
        apprAuto.addView(apprAutoTxt);
        apprAuto.setOnClickListener(v -> setAutoReviewMode(true));
        Theme.pressAnim(apprAuto);
        approvalSeg.addView(apprAuto);

        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.leftMargin = Theme.dpi(this, 6);
        r2.addView(approvalSeg, ap);
        card.addView(r2, r2p);
        updatePermPanel();
        return card;
    }

    private void updatePermPanel() {
        if (permTabs[0] == null) return;
        boolean work = "work".equals(mode);
        int lvl = work ? Store.permLevel(this) : Store.PERM_BASIC;
        boolean auto = Store.autoReview(this);
        for (int i = 0; i < 3; i++) {
            boolean on = i == lvl;
            int color = Theme.levelColor(i);
            permTabTxts[i].setTextColor(on ? color : Theme.TXT_DIM);
            permTabIcons[i].setColor(on ? color : Theme.TXT_FAINT);
            permTabs[i].setBackground(on
                    ? Theme.roundStroke(Theme.alpha(color, Theme.IS_NIGHT ? 0.16f : 0.12f), Theme.alpha(color, 0.45f), Theme.dpi(this, 1), Theme.dp(this, 7))
                    : null);
        }
        String desc;
        if (lvl == 0) desc = "直接执行，无需审批";
        else if (lvl == 2) desc = Root.rootOk() ? "Root 可用 · 敏感审批" : "Root 离线 · 需 PC 激活";
        else desc = "敏感操作审批";
        permDescTv.setText(desc);
        approvalSeg.setVisibility(lvl == 0 ? View.GONE : View.VISIBLE);
        if (lvl > 0) {
            apprHumanTxt.setTextColor(!auto ? Theme.ACCENT : Theme.TXT_DIM);
            apprHumanIcon.setColor(!auto ? Theme.ACCENT : Theme.TXT_FAINT);
            apprHuman.setBackground(!auto
                    ? Theme.roundStroke(Theme.alpha(Theme.ACCENT, 0.16f), Theme.alpha(Theme.ACCENT, 0.42f), Theme.dpi(this, 1), Theme.dp(this, 6))
                    : null);
            apprAutoTxt.setTextColor(auto ? Theme.ACCENT : Theme.TXT_DIM);
            apprAutoIcon.setColor(auto ? Theme.ACCENT : Theme.TXT_FAINT);
            apprAuto.setBackground(auto
                    ? Theme.roundStroke(Theme.alpha(Theme.ACCENT, 0.16f), Theme.alpha(Theme.ACCENT, 0.42f), Theme.dpi(this, 1), Theme.dp(this, 6))
                    : null);
        }
    }

    private void onPermTabClick(int level) {
        if (permTabs[0] == null) return;
        if (busy) {
            toast("任务进行中，先终止再切换权限");
            return;
        }
        if (level > 0 && !"work".equals(mode)) {
            if (!Overlay.hasOverlayPermission(this)) {
                requestOverlayThen(level);
                return;
            }
            enterWorkWithPerm(level);
            return;
        }
        applyPermLevel(level);
    }

    private void applyPermLevel(int level) {
        int old = Store.permLevel(this);
        Store.setPermLevel(this, level);
        if (old != level) Store.audit(this, "sys", "主页切权限：" + Tools.levelNameOf(level));
        updatePermPanel();
        if (level >= Store.PERM_ROOT) checkRootAsync();
    }

    private void enterWorkWithPerm(int level) {
        Store.setPermLevel(this, level);
        Store.audit(this, "sys", "主页切到工作 · " + Tools.levelNameOf(level) + "权限");
        Store.setMode(this, "work");
        mode = "work";
        openMode("work", true);
        toast("已切到工作模式 · " + Tools.levelNameOf(level) + "权限");
        if (level >= Store.PERM_ROOT) checkRootAsync();
    }

    private void requestOverlayThen(int level) {
        pendingWorkLevel = level;
        AlertDialog ad = new AlertDialog.Builder(this, Theme.dialogTheme())
                .setTitle("需要悬浮窗权限")
                .setMessage("工作模式执行任务时会在屏幕右侧常驻两个悬浮球（进度与强停）。请先授予「显示在其他应用上层」权限；授权返回后会自动切到工作模式 · " + Tools.levelNameOf(level) + "权限。")
                .setPositiveButton("去授权", (d, w) -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                    } catch (Throwable ignored) {
                        pendingWorkLevel = -1;
                    }
                })
                .setNegativeButton("留在聊天", (d, w) -> pendingWorkLevel = -1)
                .setOnCancelListener(d -> pendingWorkLevel = -1)
                .create();
        ad.show();
        tintDialog(ad);
    }

    private void setAutoReviewMode(boolean auto) {
        if (permTabs[0] == null) return;
        if (Store.autoReview(this) == auto) return;
        Store.setAutoReview(this, auto);
        Store.audit(this, "sys", "敏感操作审批方式：" + (auto ? "自动审核（" + Review.resolveModel(this) + "）" : "人工确认"));
        updatePermPanel();
        if (auto) toast("自动审核已开启 · 审核模型 " + Review.resolveModel(this));
        else toast("敏感操作改由你人工确认");
    }

    private void checkRootAsync() {
        new Thread(() -> {
            boolean ok = false;
            try {
                Root.refresh(getApplicationContext());
                ok = Root.rootOk();
            } catch (Throwable ignored) {
            }
            final boolean f = ok;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                toast(f ? "Root 在线，Root 档可用" : "Root 不在线：需在 PC 重新激活，Root 工具会拒绝执行");
            });
        }, "root-check").start();
    }

    private void updateModeTabs() {
        boolean work = "work".equals(mode);
        TextView chatTxt = (TextView) modeChatTab.getChildAt(2);
        TextView workTxt = (TextView) modeWorkTab.getChildAt(2);
        chatTxt.setTextColor(work ? Theme.TXT_DIM : Theme.TXT);
        workTxt.setTextColor(work ? Theme.WARN : Theme.TXT_DIM);
        chatIcon.setColor(work ? Theme.TXT_FAINT : Theme.ACCENT);
        workIcon.setColor(work ? Theme.T2 : Theme.TXT_FAINT);
        modeChatTab.setBackground(work ? null : Theme.roundStroke(Theme.alpha(Theme.ACCENT, 0.14f), Theme.alpha(Theme.ACCENT, 0.40f), Theme.dpi(this, 1), Theme.dp(this, 8)));
        modeWorkTab.setBackground(work ? Theme.roundStroke(Theme.alpha(Theme.T2, 0.16f), Theme.alpha(Theme.T2, 0.45f), Theme.dpi(this, 1), Theme.dp(this, 8)) : null);
        subTv.setText(Store.model(this));
        input.setHint(work ? "交代任务，说清楚目标就行" : "发消息…");
        updateStatus();
    }

    private void switchMode(String m) {
        if (m.equals(mode)) return;
        if (busy) {
            toast("任务进行中，先终止再切换模式");
            return;
        }
        if ("work".equals(m) && !Overlay.hasOverlayPermission(this)) {
            pendingWorkMode = true;
            AlertDialog ad = new AlertDialog.Builder(this, Theme.dialogTheme())
                    .setTitle("需要悬浮窗权限")
                    .setMessage("工作模式执行任务时会在屏幕右侧常驻两个悬浮球（进度与强停）。请先授予「显示在其他应用上层」权限；授权返回后会自动切到工作模式。")
                    .setPositiveButton("去授权", (d, w) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                        } catch (Throwable ignored) {
                            pendingWorkMode = false;
                        }
                    })
                    .setNegativeButton("留在聊天", (d, w) -> pendingWorkMode = false)
                    .setOnCancelListener(d -> pendingWorkMode = false)
                    .create();
            ad.show();
            tintDialog(ad);
            return;
        }
        applySwitchMode(m);
    }

    private void applySwitchMode(String m) {
        if (m.equals(mode)) return;
        if ("chat".equals(m) && Store.permLevel(this) > 0) {
            Store.setPermLevel(this, 0);
            Store.audit(this, "sys", "聊天模式自动回到基础权限");
            toast("聊天模式仅基础权限，已自动切回基础");
        }
        mode = m;
        Store.setMode(this, m);
        openMode(m, true);
    }

    private void openMode(String m, boolean createIfEmpty) {
        sessionId = Store.curSession(this, m);
        if (sessionId == null) sessionId = "";
        boolean exists = false;
        for (Store.Session s : Store.sessions(this, m)) if (s.id.equals(sessionId)) exists = true;
        if (!exists) {
            if (!createIfEmpty) sessionId = "";
            List<Store.Session> list = Store.sessions(this, m);
            if (!list.isEmpty()) {
                sessionId = list.get(0).id;
            } else {
                sessionId = Store.newSession(this, m, "chat".equals(m) ? "新会话" : "新任务").id;
            }
            Store.setCurSession(this, m, sessionId);
        }
        clearPendingAttachments();
        updateModeTabs();
        renderMsgs();
    }

    // ---------------- 消息渲染 ----------------
    private void renderMsgs() {
        boolean sameSession = sessionId != null && sessionId.equals(lastRenderedSession);
        int prevY = msgScroll.getScrollY();
        boolean wasNearBottom = true;
        try {
            if (sameSession && msgList.getHeight() > 0) {
                int dist = msgList.getHeight() - (prevY + msgScroll.getHeight());
                wasNearBottom = dist < Theme.dp(this, 160);
            }
        } catch (Throwable ignored) {
        }
        lastRenderedSession = sessionId == null ? "" : sessionId;
        msgList.removeAllViews();
        emptyView = null;
        JSONArray arr = sessionId.isEmpty() ? new JSONArray() : Store.msgs(this, sessionId);
        if (arr.length() == 0) {
            addEmptyState();
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role", "");
            String content = m.optString("content", "");
            if ("step".equals(role)) {
                addStepBubble(content);
            } else if ("user".equals(role)) {
                addBubble(Media.displayUserText(content, m.optJSONArray("attachments")), true, false, i);
            } else {
                addBubble(content, false, false, i);
            }
        }
        final boolean goBottom = wasNearBottom;
        final int keepY = prevY;
        msgScroll.post(() -> {
            if (goBottom) {
                msgScroll.fullScroll(View.FOCUS_DOWN);
            } else {
                int max = Math.max(0, msgList.getHeight() - msgScroll.getHeight());
                msgScroll.scrollTo(0, Math.min(keepY, max));
            }
        });
    }

    private void addEmptyState() {
        emptyView = Theme.col(this);
        emptyView.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ep.topMargin = Theme.dpi(this, 20);
        boolean work = "work".equals(mode);
        int accent = work ? Theme.T2 : Theme.ACCENT;

        // 助手徽标：圆形浅色底 + 单色图标，替代生硬的方形入口
        FrameLayout iconWrap = new FrameLayout(this);
        iconWrap.setBackground(Theme.roundStroke(Theme.alpha(accent, 0.11f), Theme.alpha(accent, 0.32f), Theme.dpi(this, 1), Theme.dp(this, 29)));
        View ic = Icons.view(this, work ? Icons.TERMINAL : Icons.SPARK, 25, accent);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(Theme.dpi(this, 25), Theme.dpi(this, 25));
        ip.gravity = Gravity.CENTER;
        iconWrap.addView(ic, ip);
        LinearLayout.LayoutParams iwp = new LinearLayout.LayoutParams(Theme.dpi(this, 58), Theme.dpi(this, 58));
        emptyView.addView(iconWrap, iwp);

        TextView title = Theme.tvBold(this, work ? "交代一个任务" : "有什么可以帮你？", 19, Theme.TXT);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Theme.dpi(this, 14);
        emptyView.addView(title, tp);

        TextView hint = Theme.tv(this, work
                ? "分步执行并说明每一步 · 权限可在主页切换"
                : "说「" + Kws.WAKE_WORD + "」或点左下角麦克风，也可直接输入", 12.5f, Theme.TXT_DIM);
        hint.setGravity(Gravity.CENTER);
        hint.setMaxWidth(Theme.dpi(this, 312));
        hint.setLineSpacing(Theme.dp(this, 4), 1f);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = Theme.dpi(this, 7);
        emptyView.addView(hint, hp);

        // 常用指令：两列快捷建议，点击即发送
        TextView cap = Theme.mono(this, "常用指令", 10, Theme.TXT_FAINT);
        cap.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = Theme.dpi(this, 26);
        cp.leftMargin = Theme.dpi(this, 4);
        cp.bottomMargin = Theme.dpi(this, 9);
        emptyView.addView(cap, cp);

        String[][] sugg = work
                ? new String[][]{{"设备与电量", "查看设备信息和电量"}, {"打开手电筒", "打开手电筒"}, {"手机应用", "列出可以打开的应用"}, {"现在几点", "现在几点了？"}}
                : new String[][]{{"现在几点", "现在几点了？"}, {"今天天气", "今天绥化天气怎么样？"}, {"打开微信", "打开微信"}, {"手机应用", "手机里都有什么应用，你能打开吗？"}};
        for (int r = 0; r < 2; r++) {
            LinearLayout row = Theme.row(this);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r > 0) rp.topMargin = Theme.dpi(this, 8);
            for (int c = 0; c < 2; c++) {
                final String label = sugg[r * 2 + c][0];
                final String query = sugg[r * 2 + c][1];
                LinearLayout chip = Theme.row(this);
                chip.setGravity(Gravity.CENTER_VERTICAL);
                chip.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 12)));
                chip.setPadding(Theme.dpi(this, 13), Theme.dpi(this, 11), Theme.dpi(this, 10), Theme.dpi(this, 11));
                TextView ctv = Theme.tvBold(this, label, 12.5f, Theme.TXT);
                chip.addView(ctv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                View arrow = Icons.view(this, Icons.CHEVRON, 12, Theme.TXT_FAINT);
                chip.addView(arrow);
                Theme.pressAnim(chip);
                chip.setOnClickListener(v -> sendFromSuggestion(query));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c == 1) clp.leftMargin = Theme.dpi(this, 8);
                row.addView(chip, clp);
            }
            emptyView.addView(row, rp);
        }

        msgList.addView(emptyView, ep);
    }

    private void addBubble(String text, boolean user, boolean error) {
        addBubble(text, user, error, -1);
    }

    private void addBubble(String text, boolean user, boolean error, int msgIdx) {
        LinearLayout row = Theme.row(this);
        if (user) {
            TextView tv = Theme.tv(this, text, 15, Color.WHITE);
            tv.setLineSpacing(Theme.dp(this, 2.5f), 1f);
            tv.setTextIsSelectable(false);
            tv.setPadding(Theme.dpi(this, 14), Theme.dpi(this, 10), Theme.dpi(this, 14), Theme.dpi(this, 10));
            tv.setMaxWidth(Theme.dpi(this, 300));
            tv.setBackground(Theme.roundStroke(Theme.USER_BUBBLE, 0, 0, Theme.dp(this, 17)));
            row.setGravity(Gravity.END);
            row.addView(tv);
            bindMsgActions(tv, text, true, false, msgIdx);
        } else if (error) {
            TextView tv = Theme.tv(this, text, 14, Theme.DANGER);
            tv.setLineSpacing(Theme.dp(this, 2.5f), 1f);
            tv.setTextIsSelectable(true);
            tv.setPadding(Theme.dpi(this, 14), Theme.dpi(this, 11), Theme.dpi(this, 14), Theme.dpi(this, 11));
            tv.setBackground(Theme.roundStroke(Theme.alpha(Theme.DANGER, 0.07f), Theme.alpha(Theme.DANGER, 0.28f), Theme.dpi(this, 1), Theme.dp(this, 16)));
            row.setGravity(Gravity.START);
            row.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            // 助手消息：整宽卡片 + Markdown 排版，长按可复制 / 重新生成
            LinearLayout card = Theme.col(this);
            card.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 16)));
            card.setPadding(Theme.dpi(this, 15), Theme.dpi(this, 11), Theme.dpi(this, 15), Theme.dpi(this, 12));
            card.addView(Md.view(this, text));
            row.setGravity(Gravity.START);
            row.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            bindMsgActions(card, text, false, false, msgIdx);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dpi(this, 10);
        msgList.addView(row, lp);
        Theme.fadeIn(row, 0);
    }

    /** 递归绑定长按（Markdown 内部子 View 也能响应）。 */
    private void bindMsgActions(View v, String raw, boolean user, boolean error, int msgIdx) {
        if (v == null) return;
        v.setOnLongClickListener(x -> {
            showMsgActions(raw, user, error, msgIdx);
            return true;
        });
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) bindMsgActions(g.getChildAt(i), raw, user, error, msgIdx);
        }
    }

    private void showMsgActions(final String raw, boolean user, boolean error, final int msgIdx) {
        boolean canRegen = !user && !error && msgIdx >= 0 && "chat".equals(mode) && !busy;
        final String[] items = canRegen ? new String[]{"复制文本", "重新生成"} : new String[]{"复制文本"};
        AlertDialog ad = new AlertDialog.Builder(this, Theme.dialogTheme())
                .setTitle("消息操作")
                .setItems(items, (d, w) -> {
                    if (w == 0) {
                        copyText(raw);
                    } else if (w == 1) {
                        regenerate(msgIdx);
                    }
                })
                .create();
        ad.show();
        tintDialog(ad);
    }

    private void copyText(String text) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("486", text));
            toast("已复制");
        } catch (Throwable t) {
            toast("复制失败");
        }
    }

    /** 重新生成指定的助手回答：保留用户问题之前的历史，删除该轮及之后的记录后重发。 */
    private void regenerate(int msgIdx) {
        if (busy) { toast("正在回复中，请先停止"); return; }
        if (sessionId != null && Chat.isActive(sessionId)) { toast("后台还在生成上一条回答，请稍候…"); return; }
        try {
            JSONArray arr = Store.msgs(this, sessionId);
            if (msgIdx < 0 || msgIdx >= arr.length()) return;
            int u = -1;
            for (int k = Math.min(msgIdx, arr.length() - 1); k >= 0; k--) {
                JSONObject m = arr.optJSONObject(k);
                if (m != null && "user".equals(m.optString("role"))) { u = k; break; }
            }
            if (u < 0) return;
            JSONObject uMsg = arr.optJSONObject(u);
            String q = uMsg.optString("content", "");
            JSONArray atts = uMsg.optJSONArray("attachments");
            if (q.trim().isEmpty() && (atts == null || atts.length() == 0)) return;
            JSONArray kept = new JSONArray();
            for (int k = 0; k < u; k++) {
                JSONObject km = arr.optJSONObject(k);
                if (km != null) km.remove("sum");
                kept.put(arr.opt(k));
            }
            // 删除该轮及之后的消息后，旧摘要不再完整覆盖剩余历史：清空摘要与压缩标记，避免模型上下文错乱
            Store.setSummary(this, sessionId, "");
            Store.saveMsgs(this, sessionId, kept);
            renderMsgs();
            if (emptyView != null) { msgList.removeView(emptyView); emptyView = null; }
            addBubble(Media.displayUserText(q, atts), true, false, -1);
            scrollBottomForce();
            sendText(q, atts);
            Store.audit(this, "sys", "重新生成回答：" + Theme.ellipsize(q, 40));
        } catch (Throwable t) {
            toast("重新生成失败：" + t.getClass().getSimpleName());
        }
    }

    private void addStepBubble(String text) {
        TextView tv = Theme.mono(this, "› " + text.replace("🔧 ", "").replace("✨ ", ""), 11.5f, Theme.TXT_DIM);
        tv.setLineSpacing(Theme.dp(this, 2), 1f);
        tv.setPadding(Theme.dpi(this, 10), Theme.dpi(this, 8), Theme.dpi(this, 10), Theme.dpi(this, 8));
        tv.setBackground(Theme.roundStroke(Theme.INSET, Theme.BORDER_SOFT, Theme.dpi(this, 1), Theme.dp(this, 8)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dpi(this, 8);
        msgList.addView(tv, lp);
    }

    private void scrollBottom() {
        scrollBottom(false);
    }

    private void scrollBottomForce() {
        scrollBottom(true);
    }

    /** 智能滚动：只有本来就在底部附近（或强制）才跟随新内容；用户上滑回看历史时不被流式输出拉走。 */
    private void scrollBottom(boolean force) {
        msgScroll.post(() -> {
            try {
                if (force) {
                    msgScroll.fullScroll(View.FOCUS_DOWN);
                    return;
                }
                if (msgList.getHeight() == 0) return;
                int dist = msgList.getHeight() - (msgScroll.getScrollY() + msgScroll.getHeight());
                if (dist < Theme.dp(this, 180)) msgScroll.fullScroll(View.FOCUS_DOWN);
            } catch (Throwable ignored) {
            }
        });
    }

    // ---------------- 发送 / 流式 ----------------
    /** 输入框右侧按钮在「发送」与「停止」之间切换：生成中一眼可见、一下可停。 */
    private void updateSendButton() {
        if (sendBtn == null || sendIcon == null) return;
        if (busy) {
            sendBtn.setBackground(Theme.roundStroke(Theme.SURFACE2, Theme.alpha(Theme.DANGER, 0.55f), Theme.dpi(this, 1), Theme.dp(this, 20)));
            sendIcon.setColor(Theme.DANGER);
            sendIcon.setIcon(Icons.STOP);
        } else {
            sendBtn.setBackground(Theme.roundStroke(Theme.ACCENT, 0, 0, Theme.dp(this, 20)));
            sendIcon.setColor(Color.WHITE);
            sendIcon.setIcon(Icons.SEND);
        }
    }

    private void sendFromSuggestion(String q) {
        if (busy) { toast("正在回复中，请先点停止"); return; }
        input.setText(q);
        sendFromInput();
    }

    private void sendFromInput() {
        String t = input.getText() == null ? "" : input.getText().toString().trim();
        boolean hasAtt = pendingAttachments.length() > 0;
        if (t.isEmpty() && !hasAtt) return;
        if (busy) {
            toast("正在回复中，点右下角停止按钮可随时打断");
            return;
        }
        if (mediaBusy) { toast("附件还在处理中，请稍候…"); return; }
        if (sessionId != null && Chat.isActive(sessionId)) {
            toast("后台还在生成上一条回答，请稍候…");
            return;
        }
        String cfgErr = Chat.configError(this);
        if (cfgErr != null) {
            // 配置不完整：保留输入框/附件，不清空、不插入临时气泡，直接提示去设置
            toast(cfgErr);
            return;
        }
        final JSONArray atts = hasAtt ? pendingAttachments : null;
        pendingAttachments = new JSONArray();
        refreshAttachTray();
        if (t.isEmpty()) t = Media.hasVideo(atts) ? "看看这个视频讲了什么" : "看看这张图片";
        input.setText("");
        hideKb();
        if (emptyView != null) {
            msgList.removeView(emptyView);
            emptyView = null;
        }
        addBubble(Media.displayUserText(t, atts), true, false, -1);
        scrollBottomForce();
        sendText(t, atts);
    }

    private void hideKb() {
        try {
            android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
        try { input.clearFocus(); } catch (Throwable ignored) {
        }
    }

    private void sendText(String q) {
        sendText(q, null);
    }

    private void sendText(String q, JSONArray attachments) {
        if (sessionId == null || sessionId.isEmpty()) openMode(mode, true);
        busy = true;
        streamSb.setLength(0);
        streamRenderAt = 0;
        streamRow = Theme.col(this);
        int sp = Theme.dpi(this, 15);
        streamRow.setPadding(sp, Theme.dpi(this, 11), sp, Theme.dpi(this, 12));
        streamRow.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 16)));
        streamMd = new Md.MdView(this);
        streamMd.setMarkdown("正在生成…");
        streamRow.addView(streamMd);
        streamRow.setClickable(true);
        streamRow.setOnClickListener(v -> { if (busy) stopTask(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dpi(this, 10);
        msgList.addView(streamRow, lp);
        scrollBottomForce();

        updateSendButton();
        if ("work".equals(mode)) {
            if (Overlay.hasOverlayPermission(this)) Overlay.get(this).show("任务", this::stopTask);
        }
        updateStatus();

        final int mySeq = ++mainTaskSeq;
        final String mySid = sessionId;
        task = Chat.send(this, mode, sessionId, q, attachments, new Chat.Ui() {
            @Override
            public void onDelta(String piece) {
                ui.post(() -> {
                    if (mySeq != mainTaskSeq || streamMd == null) return;
                    streamSb.append(piece);
                    long now = System.currentTimeMillis();
                    if (now - streamRenderAt >= 90 || streamSb.length() < 3) {
                        streamRenderAt = now;
                        streamMd.setMarkdown(streamSb.toString());
                        scrollBottom();
                    }
                });
            }

            @Override
            public void onTool(String name, String brief) {
            }

            @Override
            public void onStep(String text) {
                ui.post(() -> {
                    if (mySeq != mainTaskSeq) return;
                    addStepBubble(text);
                    if (streamRow != null) {
                        msgList.removeView(streamRow);
                        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        rp.topMargin = Theme.dpi(MainActivity.this, 10);
                        msgList.addView(streamRow, rp);
                    }
                    scrollBottom();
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
                    if (mySeq != mainTaskSeq) {
                        // 用户已停止/替换了这次请求：后台线程把半截回答与「已停止回复」落盘后刷新
                        if (mySid != null && mySid.equals(sessionId)) refreshAfterStop(mySid, 0);
                        return;
                    }
                    finishTask();
                    // 无论成功还是失败都从持久化历史重建消息区：用户提问已落库，错误只作为临时气泡，不再残留「正在生成…」
                    renderMsgs();
                    if (error != null && !error.isEmpty()) {
                        addBubble(error, false, true);
                        scrollBottomForce();
                    }
                    updateStatus();
                });
            }
        });
    }

    /** 停止后等后台线程真正落盘（ACTIVE 归零或超时）再刷新，避免竞态下把半截回答/停止标记漏掉。 */
    private void refreshAfterStop(String sid, int attempt) {
        ui.postDelayed(() -> {
            if (isFinishing() || isDestroyed() || busy) return;
            if (sid == null || !sid.equals(sessionId)) return;
            if (Chat.isActive(sid) && attempt < 20) {
                refreshAfterStop(sid, attempt + 1);
                return;
            }
            if (pageStack.isEmpty()) renderMsgs();
            updateStatus();
        }, 200);
    }

    private boolean askBlocking(String title, String detail) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        synchronized (confirmLock) {
            confirmResult = false;
            confirmLatch = latch;
        }
        ui.post(() -> {
            // 对话框还没弹出就被停止/取消：不再显示
            if (isFinishing() || isDestroyed() || latch.getCount() == 0) {
                latch.countDown();
                return;
            }
            try {
                AlertDialog ad = new AlertDialog.Builder(MainActivity.this, Theme.dialogTheme())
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
                tintDialog(ad);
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
            if (!latch.await(90, TimeUnit.SECONDS)) timedOut = true;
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

    /** 供停止任务/取消操作在 UI 线程立即关闭阻塞确认框并解除等待。 */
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

    private void stopTask() {
        if (!busy) return;
        boolean isChat = "chat".equals(mode);
        mainTaskSeq++; // 旧请求的回调全部作废，防止停止后马上发新消息被旧 onDone 误伤
        cancelPendingConfirm();
        if (task != null) {
            try { task.cancel(); } catch (Throwable ignored) {}
            task = null;
        }
        busy = false;
        updateSendButton();
        try { Overlay.get(this).hide(); } catch (Throwable ignored) {}
        Store.audit(this, "sys", isChat ? "用户停止回复" : "用户强制终止任务");
        final String sidAtStop = sessionId;
        // 立即清掉流式占位；停止标记由 Chat 落盘，等后台收尾完成后重建消息区
        renderMsgs();
        refreshAfterStop(sidAtStop, 0);
        updateStatus();
    }

    private void finishTask() {
        busy = false;
        task = null;
        confirmDialog = null;
        confirmLatch = null;
        updateSendButton();
        try { Overlay.get(this).hide(); } catch (Throwable ignored) {}
    }

    private void updateStatus() {
        updatePermPanel();
    }

    // ---------------- 会话抽屉 ----------------
    private void openDrawer() {
        final String m = mode;
        LinearLayout wrap = Theme.col(this);
        wrap.setBackgroundColor(Theme.SCRIM);
        wrap.setOnClickListener(v -> host.removeView(wrap));

        LinearLayout sheet = Theme.col(this);
        sheet.setBackground(Theme.roundStroke(Theme.SHEET, Theme.BORDER, Theme.dpi(this, 1), 0));
        sheet.setClickable(true);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(Theme.dpi(this, 312), ViewGroup.LayoutParams.MATCH_PARENT);
        sp.gravity = Gravity.START;

        // 头部
        LinearLayout head = Theme.row(this);
        head.setPadding(Theme.dpi(this, 16), Theme.dpi(this, 48), Theme.dpi(this, 12), Theme.dpi(this, 8));
        TextView title = Theme.tvBold(this, ("work".equals(m) ? "工作记录" : "聊天记录"), 17, Theme.TXT);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View close = drawerIcon(Icons.CLOSE, v -> host.removeView(wrap));
        head.addView(close);
        sheet.addView(head);

        // 新建
        LinearLayout newRow = Theme.row(this);
        newRow.setGravity(Gravity.CENTER);
        newRow.setBackground(Theme.roundStroke(Theme.SURFACE2, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 10)));
        newRow.setPadding(Theme.dpi(this, 12), 0, Theme.dpi(this, 12), 0);
        newRow.addView(Icons.view(this, Icons.PLUS, 16, Theme.ACCENT));
        newRow.addView(Theme.hspace(this, 8));
        newRow.addView(Theme.tvBold(this, "新建" + ("work".equals(m) ? "任务" : "会话"), 13.5f, Theme.TXT));
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dpi(this, 44));
        np.leftMargin = Theme.dpi(this, 14); np.rightMargin = Theme.dpi(this, 14); np.topMargin = Theme.dpi(this, 4);
        sheet.addView(newRow, np);
        Theme.pressAnim(newRow);
        newRow.setOnClickListener(v -> {
            if (busy) { toast("任务进行中"); return; }
            openMode(m, true);
            Store.Session s = Store.newSession(this, m, "work".equals(m) ? "新任务" : "新会话");
            Store.setCurSession(this, m, s.id);
            sessionId = s.id;
            openMode(m, false);
            host.removeView(wrap);
        });

        TextView sec = Theme.label(this, "全部会话");
        sec.setPadding(Theme.dpi(this, 18), Theme.dpi(this, 16), 0, Theme.dpi(this, 6));
        sheet.addView(sec);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = Theme.col(this);
        list.setPadding(Theme.dpi(this, 10), 0, Theme.dpi(this, 10), Theme.dpi(this, 16));
        List<Store.Session> sessions = Store.sessions(this, m);
        if (sessions.isEmpty()) {
            TextView e = Theme.tv(this, "还没有会话", 12.5f, Theme.TXT_DIM);
            e.setPadding(Theme.dpi(this, 8), Theme.dpi(this, 8), 0, 0);
            list.addView(e);
        }
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        for (Store.Session s : sessions) {
            boolean active = s.id.equals(sessionId);
            LinearLayout item = Theme.row(this);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setBackground(active
                    ? Theme.roundStroke(Theme.alpha(Theme.ACCENT, 0.10f), Theme.alpha(Theme.ACCENT, 0.32f), Theme.dpi(this, 1), Theme.dp(this, 10))
                    : Theme.roundStroke(0, 0, 0, Theme.dp(this, 10)));
            item.setPadding(Theme.dpi(this, 12), Theme.dpi(this, 10), Theme.dpi(this, 4), Theme.dpi(this, 10));
            LinearLayout col = Theme.col(this);
            TextView nm = Theme.tvBold(this, s.title, 14, Theme.TXT);
            nm.setMaxLines(1);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(nm);
            int mc = 0;
            try { mc = Store.msgs(this, s.id).length(); } catch (Throwable ignored) {}
            final int msgCount = mc;
            TextView tm = Theme.mono(this, f.format(new Date(s.updated)) + " · " + msgCount + " 条", 10, Theme.TXT_FAINT);
            LinearLayout.LayoutParams tmp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tmp.topMargin = Theme.dpi(this, 3);
            col.addView(tm, tmp);
            item.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            FrameLayout del = new FrameLayout(this);
            del.setClickable(true);
            View delIcon = Icons.view(this, Icons.TRASH, 14, Theme.TXT_DIM);
            del.addView(delIcon, new FrameLayout.LayoutParams(Theme.dpi(this, 14), Theme.dpi(this, 14), Gravity.CENTER));
            del.setOnClickListener(v -> {
                if (Chat.isActive(s.id) || (busy && s.id.equals(sessionId))) {
                    toast("这个会话还在生成回答，请先停止再删除");
                    return;
                }
                AlertDialog ad = new AlertDialog.Builder(this, Theme.dialogTheme())
                        .setTitle("删除会话")
                        .setMessage("「" + Theme.ellipsize(s.title, 24) + "」及其中的 " + msgCount + " 条消息将被删除，无法恢复。")
                        .setPositiveButton("删除", (d, w) -> {
                            if (Chat.isActive(s.id) || (busy && s.id.equals(sessionId))) {
                                toast("这个会话还在生成回答，请先停止再删除");
                                return;
                            }
                            boolean wasCurrent = s.id.equals(sessionId);
                            Store.deleteSession(this, s.id);
                            if (wasCurrent) {
                                sessionId = "";
                                Store.setCurSession(this, m, "");
                            }
                            host.removeView(wrap);
                            if (wasCurrent || Store.sessions(this, m).isEmpty() || !Store.curSession(this, m).equals(sessionId)) {
                                openMode(m, true);
                            }
                        })
                        .setNegativeButton("取消", null)
                        .create();
                ad.show();
                tintDialog(ad);
            });
            item.addView(del, new LinearLayout.LayoutParams(Theme.dpi(this, 34), Theme.dpi(this, 34)));
            item.setOnClickListener(v -> {
                if (busy) { toast("任务进行中"); return; }
                if (!s.id.equals(sessionId)) {
                    sessionId = s.id;
                    Store.setCurSession(this, m, s.id);
                    renderMsgs();
                    scrollBottomForce();
                }
                host.removeView(wrap);
            });
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ip.topMargin = Theme.dpi(this, 4);
            list.addView(item, ip);
        }
        sv.addView(list);
        sheet.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        wrap.addView(sheet, sp);
        wrap.setOnClickListener(v -> host.removeView(wrap));
        sheet.setOnClickListener(v -> { });
        sheet.setTranslationX(-Theme.dp(this, 320));
        host.addView(wrap, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        Theme.fadeIn(wrap, 0);
        sheet.animate().translationX(0f).setDuration(230)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    private View drawerIcon(int icon, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(this);
        f.addView(Icons.view(this, icon, 18, Theme.TXT_DIM), new FrameLayout.LayoutParams(Theme.dpi(this, 18), Theme.dpi(this, 18), Gravity.CENTER));
        f.setClickable(true);
        f.setOnClickListener(l);
        Theme.pressAnim(f);
        f.setLayoutParams(new LinearLayout.LayoutParams(Theme.dpi(this, 36), Theme.dpi(this, 36)));
        return f;
    }

    // =====================================================================
    // 页面导航
    // =====================================================================
    private View createPage(String key) {
        switch (key) {
            case "persona": return pagePersona();
            case "model": return pageModel();
            case "speech": return pageSpeech();
            case "perm": return pagePerm();
            case "reviews": return pageReviews();
            case "memory": return pageMemory();
            case "mytools": return pageMyTools();
            case "maint": return pageMaint();
            case "about": return pageAbout();
            default: return pageSettings();
        }
    }

    private void openPage(String key) {
        View v = createPage(key);
        host.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageStack.add(v);
        pageKeys.add(key);
        currentPage = key;
        syncPageAccessibility();
        // v0.4 页面进入：淡入 + 轻微右移，工具感更顺滑
        v.setAlpha(0f);
        v.setTranslationX(Theme.dp(this, 18));
        v.animate().alpha(1f).translationX(0f).setDuration(200)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    /** 重建栈顶页面（保持页面栈深度），用于关闭子页面、返回前台或授权返回后刷新权限/设置摘要。 */
    private void rebuildTopPage() {
        if (pageStack.isEmpty() || pageKeys.isEmpty()) return;
        String key = pageKeys.get(pageKeys.size() - 1);
        if (!"perm".equals(key) && !"settings".equals(key)) return;
        View old = pageStack.remove(pageStack.size() - 1);
        pageKeys.remove(pageKeys.size() - 1);
        if (old != null && old.getParent() == host) host.removeView(old);
        View v = createPage(key);
        host.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageStack.add(v);
        pageKeys.add(key);
        currentPage = key;
        syncPageAccessibility();
        v.setAlpha(0f);
        v.animate().alpha(1f).setDuration(160).start();
    }

    @Override
    public void onBackPressed() {
        if (!pageStack.isEmpty()) {
            closePage(pageStack.get(pageStack.size() - 1));
            return;
        }
        if (host != null && host.getChildCount() > 1) {
            View top = host.getChildAt(host.getChildCount() - 1);
            if (top != chatScreen) { host.removeView(top); syncPageAccessibility(); return; }
        }
        super.onBackPressed();
    }

    /** 只让最上层页面暴露给无障碍/屏幕观察，避免被遮挡的底层页面元素混进 ui_observe 结果。 */
    private void syncPageAccessibility() {
        if (host == null) return;
        int n = host.getChildCount();
        for (int i = 0; i < n; i++) {
            View ch = host.getChildAt(i);
            if (ch == null) continue;
            ch.setImportantForAccessibility(i == n - 1
                    ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
    }

    private void closePage(View v) {
        int idx = pageStack.indexOf(v);
        if (v != null && v.getParent() == host) host.removeView(v);
        if (idx >= 0) {
            pageStack.remove(idx);
            if (idx < pageKeys.size()) pageKeys.remove(idx);
        }
        if (!pageStack.isEmpty() && pageKeys.size() > pageStack.size()) {
            while (pageKeys.size() > pageStack.size()) pageKeys.remove(pageKeys.size() - 1);
        }
        syncPageAccessibility();
        currentPage = pageKeys.isEmpty() ? "" : pageKeys.get(pageKeys.size() - 1);
        if (pageStack.isEmpty()) updateModeTabs();
        else rebuildTopPage();
        if (!busy && pageStack.isEmpty()) renderMsgs();
    }

    private LinearLayout basePage(String title, String sub) {
        LinearLayout page = Theme.col(this);
        page.setBackgroundColor(Theme.BG0);
        LinearLayout head = Theme.row(this);
        head.setPadding(Theme.dpi(this, 12), Theme.dpi(this, 44), Theme.dpi(this, 16), Theme.dpi(this, 8));
        View back = Theme.iconButton(this, Icons.BACK, Theme.TXT, v -> closePage(page));
        head.addView(back);
        LinearLayout tt = Theme.col(this);
        LinearLayout.LayoutParams ttp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ttp.leftMargin = Theme.dpi(this, 12);
        TextView t = Theme.tvBold(this, title, 19, Theme.TXT);
        tt.addView(t);
        if (sub != null) {
            TextView st = Theme.tv(this, sub, 11.5f, Theme.TXT_DIM);
            LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stp.topMargin = Theme.dpi(this, 2);
            tt.addView(st, stp);
        }
        head.addView(tt, ttp);
        page.addView(head);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout body = Theme.col(this);
        body.setPadding(Theme.dpi(this, 16), Theme.dpi(this, 6), Theme.dpi(this, 16), Theme.dpi(this, 36));
        sv.addView(body);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        page.setTag(body);
        return page;
    }

    private LinearLayout body(LinearLayout page) {
        return (LinearLayout) page.getTag();
    }

    private void sectionLabel(LinearLayout body, String text) {
        TextView t = Theme.label(this, text);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Theme.dpi(this, 4);
        lp.topMargin = Theme.dpi(this, 18);
        lp.bottomMargin = Theme.dpi(this, 8);
        body.addView(t, lp);
    }

    private LinearLayout groupCard() {
        LinearLayout c = Theme.col(this);
        c.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 12)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        return c;
    }

    private void addGroup(LinearLayout body, LinearLayout card) {
        body.addView(card);
    }

    private View insetDivider() {
        View line = new View(this);
        line.setBackgroundColor(Theme.DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Theme.dpi(this, 1)));
        lp.leftMargin = Theme.dpi(this, 46);
        line.setLayoutParams(lp);
        return line;
    }

    private String restoreSummary() {
        int n = Store.changes(this).length();
        return n == 0 ? "当前没有待恢复的 Root 改动" : (n + " 项待恢复 · 还原 CPU 等参数原值");
    }

    /** 设置页「一键恢复」入口：待恢复项一眼可见，点按确认后直接还原全部 Root 改动。 */
    private LinearLayout restoreSettingsRow() {
        LinearLayout row = Theme.row(this);
        row.setPadding(Theme.dpi(this, 14), Theme.dpi(this, 13), Theme.dpi(this, 12), Theme.dpi(this, 13));
        View ic = Icons.view(this, Icons.HISTORY, 19, Theme.TXT_DIM);
        row.addView(ic, new LinearLayout.LayoutParams(Theme.dpi(this, 20), Theme.dpi(this, 20)));
        LinearLayout col = Theme.col(this);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cp.leftMargin = Theme.dpi(this, 12);
        col.addView(Theme.tvBold(this, "一键恢复 Root 改动", 14.5f, Theme.TXT));
        restoreSubTv = Theme.tv(this, restoreSummary(), 11.5f, Theme.TXT_DIM);
        restoreSubTv.setMaxLines(1);
        restoreSubTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stp.topMargin = Theme.dpi(this, 3);
        col.addView(restoreSubTv, stp);
        row.addView(col, cp);
        row.addView(Icons.view(this, Icons.CHEVRON, 15, Theme.TXT_FAINT));
        row.setClickable(true);
        row.setOnClickListener(v -> confirmRestoreAll(() -> {
            if (restoreSubTv != null) restoreSubTv.setText(restoreSummary());
        }));
        Theme.pressAnim(row);
        return row;
    }

    private void confirmRestoreAll(Runnable after) {
        int n = Store.changes(this).length();
        if (n == 0) {
            toast("当前没有待恢复的 Root 改动");
            return;
        }
        AlertDialog ad = new AlertDialog.Builder(this, Theme.dialogTheme())
                .setTitle("一键恢复全部 Root 改动？")
                .setMessage("将把 " + n + " 项已记录的 Root 改动恢复为修改前的原值（例如 CPU 频率上下限 / 调速器），不影响其他数据。")
                .setPositiveButton("一键恢复", (d, w) -> doRestoreAll(after))
                .setNegativeButton("取消", null)
                .create();
        ad.show();
        Theme.styleDialog(ad, this);
        try {
            if (ad.getButton(AlertDialog.BUTTON_POSITIVE) != null) ad.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(Theme.DANGER);
        } catch (Throwable ignored) {
        }
    }

    private void doRestoreAll(Runnable after) {
        if (restoringAll) return;
        restoringAll = true;
        toast("正在恢复全部 Root 改动…");
        new Thread(() -> {
            String msg;
            try {
                Tools.Out out = Tools.exec(MainActivity.this, "cpu_restore_all", new JSONObject());
                msg = out.text == null ? "恢复完成" : out.text;
                Store.audit(MainActivity.this, "root", "一键恢复全部 Root 改动：" + Theme.ellipsize(msg, 120));
            } catch (Throwable t) {
                msg = "恢复失败：" + t.getClass().getSimpleName();
            }
            final String fm = msg;
            ui.post(() -> {
                restoringAll = false;
                toast(fm);
                if (after != null) {
                    try { after.run(); } catch (Throwable ignored) {}
                }
            });
        }, "restore-all").start();
    }

    private LinearLayout settingsRow(int icon, String title, String sub, Runnable onClick) {
        LinearLayout row = Theme.row(this);
        row.setPadding(Theme.dpi(this, 14), Theme.dpi(this, 13), Theme.dpi(this, 12), Theme.dpi(this, 13));
        View ic = Icons.view(this, icon, 19, Theme.TXT_DIM);
        row.addView(ic, new LinearLayout.LayoutParams(Theme.dpi(this, 20), Theme.dpi(this, 20)));
        LinearLayout col = Theme.col(this);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cp.leftMargin = Theme.dpi(this, 12);
        col.addView(Theme.tvBold(this, title, 14.5f, Theme.TXT));
        if (sub != null && !sub.isEmpty()) {
            TextView st = Theme.tv(this, sub, 11.5f, Theme.TXT_DIM);
            st.setMaxLines(1);
            st.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stp.topMargin = Theme.dpi(this, 3);
            col.addView(st, stp);
        }
        row.addView(col, cp);
        row.addView(Icons.view(this, Icons.CHEVRON, 15, Theme.TXT_FAINT));
        row.setClickable(true);
        row.setOnClickListener(v -> onClick.run());
        Theme.pressAnim(row);
        return row;
    }

    private LinearLayout cardView() {
        LinearLayout c = Theme.col(this);
        c.setBackground(Theme.roundStroke(Theme.SURFACE, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 12)));
        c.setPadding(Theme.dpi(this, 14), Theme.dpi(this, 12), Theme.dpi(this, 14), Theme.dpi(this, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dpi(this, 12);
        c.setLayoutParams(lp);
        return c;
    }

    private void addCard(LinearLayout body, LinearLayout card) {
        body.addView(card);
    }

    private LinearLayout noteCard(String text) {
        LinearLayout c = Theme.col(this);
        c.setPadding(Theme.dpi(this, 4), Theme.dpi(this, 6), Theme.dpi(this, 4), Theme.dpi(this, 6));
        TextView t = Theme.tv(this, text, 11.5f, Theme.TXT_FAINT);
        t.setLineSpacing(Theme.dp(this, 3), 1f);
        c.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dpi(this, 8);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView label(String text, int color) {
        TextView t = Theme.tvBold(this, text, 13.5f, color);
        t.setPadding(0, Theme.dpi(this, 2), 0, Theme.dpi(this, 8));
        return t;
    }

    private TextView desc(String text) {
        TextView t = Theme.tv(this, text, 12, Theme.TXT_DIM);
        t.setLineSpacing(Theme.dp(this, 2.5f), 1f);
        return t;
    }

    private EditText field(String hint, String val, boolean multi) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Theme.TXT_FAINT);
        e.setTextColor(Theme.TXT);
        e.setTextSize(14);
        e.setText(val == null ? "" : val);
        e.setBackground(Theme.roundStroke(Theme.INSET, Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 10)));
        e.setPadding(Theme.dpi(this, 12), Theme.dpi(this, 10), Theme.dpi(this, 12), Theme.dpi(this, 10));
        if (multi) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            e.setMinLines(4);
            e.setGravity(Gravity.TOP);
        } else {
            e.setSingleLine(true);
        }
        return e;
    }

    private Switch sw(boolean on) {
        Switch s = new Switch(this);
        s.setChecked(on);
        s.setThumbTintList(android.content.res.ColorStateList.valueOf(on ? Theme.ACCENT : Theme.SWITCH_OFF));
        s.setTrackTintList(android.content.res.ColorStateList.valueOf(on ? Theme.alpha(Theme.ACCENT, 0.55f) : Theme.TRACK_OFF));
        s.setOnCheckedChangeListener((b, v) -> {
            ((Switch) b).setThumbTintList(android.content.res.ColorStateList.valueOf(v ? Theme.ACCENT : Theme.SWITCH_OFF));
            ((Switch) b).setTrackTintList(android.content.res.ColorStateList.valueOf(v ? Theme.alpha(Theme.ACCENT, 0.55f) : Theme.TRACK_OFF));
        });
        return s;
    }

    private LinearLayout rowSwitch(String title, String sub, Switch s) {
        LinearLayout row = Theme.row(this);
        row.setPadding(0, Theme.dpi(this, 6), 0, Theme.dpi(this, 6));
        LinearLayout col = Theme.col(this);
        col.addView(Theme.tvBold(this, title, 14, Theme.TXT));
        if (sub != null && !sub.isEmpty()) col.addView(Theme.tv(this, sub, 11.5f, Theme.TXT_DIM));
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(s);
        return row;
    }

    // ---------------- 设置首页 ----------------
    private String modelKeySummary() {
        JSONObject p = Store.activeProvider(this);
        boolean has = !p.optString("apiKey", "").trim().isEmpty();
        if (Store.isOfficialProvider(p)) return "Key " + (has ? "已保存" : "未设置");
        return has ? "Key 已保存" : "Key 未设置（可空）";
    }

    private View pageSettings() {
        LinearLayout p = basePage("设置", null);
        LinearLayout b = body(p);

        sectionLabel(b, "对话");
        LinearLayout g1 = groupCard();
        g1.addView(settingsRow(Icons.USER, "人设", Theme.ellipsize(Store.persona(this).replace("\n", " "), 30), () -> openPage("persona")));
        g1.addView(insetDivider());
        g1.addView(settingsRow(Icons.CPU, "模型与 API", Store.providerSummary(this) + " · " + modelKeySummary(), () -> openPage("model")));
        g1.addView(insetDivider());
        g1.addView(settingsRow(Icons.DATABASE, "长期记忆", Store.memory(this).size() + " 条 · 仅聊天模式使用", () -> openPage("memory")));
        addGroup(b, g1);

        sectionLabel(b, "语音");
        LinearLayout g2 = groupCard();
        g2.addView(settingsRow(Icons.MIC, "语音与唤醒", "唤醒词「" + Kws.WAKE_WORD + "」· 语音识别自检", () -> openPage("speech")));
        addGroup(b, g2);

        sectionLabel(b, "工具与权限");
        LinearLayout g3 = groupCard();
        g3.addView(settingsRow(Icons.SHIELD_CHECK, "权限与审核", "基础 / 敏感 / Root · 自动审核 · 审计", () -> openPage("perm")));
        g3.addView(insetDivider());
        g3.addView(settingsRow(Icons.SCALE, "审核记录", reviewSummary(), () -> openPage("reviews")));
        g3.addView(insetDivider());
        g3.addView(settingsRow(Icons.TOOLBOX, "我的工具", Store.myTools(this).length() + " 个自造工具", () -> openPage("mytools")));
        addGroup(b, g3);

        sectionLabel(b, "系统");
        LinearLayout g4 = groupCard();
        g4.addView(restoreSettingsRow());
        g4.addView(insetDivider());
        g4.addView(settingsRow(Icons.POWER, "高级与维护", "电源键接管 · 切回原生 · 服务自诊", () -> openPage("maint")));
        g4.addView(insetDivider());
        g4.addView(settingsRow(Icons.INFO, "关于 486", "v1.0 · 使用说明与首次引导", () -> openPage("about")));
        addGroup(b, g4);

        TextView ver = Theme.mono(this, "486  v1.0  ·  2026-12-19", 10.5f, Theme.TXT_FAINT);
        ver.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.topMargin = Theme.dpi(this, 26);
        b.addView(ver, vp);
        return p;
    }

    // ---------------- 人设 ----------------
    private View pagePersona() {
        LinearLayout p = basePage("人设", "486 的性格与说话风格");
        LinearLayout b = body(p);
        LinearLayout c = cardView();
        c.addView(label("预设", Theme.TXT_DIM));
        LinearLayout chipsWrap = Theme.col(this);
        TextView statusTv = Theme.tv(this, "", 12, Theme.ACCENT2);
        statusTv.setPadding(0, Theme.dpi(this, 8), 0, 0);
        for (int rowI = 0; rowI < 2; rowI++) {
            LinearLayout chipRow = Theme.row(this);
            for (int colI = 0; colI < 2; colI++) {
                final String name = Store.PERSONA_PRESETS[rowI * 2 + colI];
                TextView chip = Theme.ghostButton(this, name, Theme.TXT, v -> {
                    if (pageInput != null) pageInput.setText(Store.personaPreset(name));
                    if (statusTv.getParent() != null) statusTv.setText("已填入预设「" + name + "」，保存后生效");
                });
                chip.setTextSize(13);
                chip.setMinHeight(Theme.dpi(this, 40));
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                cp.rightMargin = colI == 0 ? Theme.dpi(this, 8) : 0;
                cp.topMargin = rowI == 0 ? 0 : Theme.dpi(this, 8);
                chipRow.addView(chip, cp);
            }
            chipsWrap.addView(chipRow);
        }
        c.addView(chipsWrap);
        c.addView(Theme.space(this, 12));
        final EditText personaInput = field("描述 486 的人设…", Store.persona(this), true);
        pageInput = personaInput;
        c.addView(personaInput);
        c.addView(Theme.space(this, 10));
        LinearLayout btns = Theme.row(this);
        TextView save = Theme.button(this, "保存人设", Theme.ACCENT, v -> {
            String t = personaInput.getText().toString().trim();
            Store.setPersona(this, t.isEmpty() ? Store.PERSONA_DEFAULT : t);
            Store.audit(this, "sys", "修改人设");
            if (statusTv.getParent() != null) statusTv.setText("已保存，下一条消息起生效");
            toast("人设已保存");
            rebuildPersonaPreview(b);
        });
        save.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btns.addView(save);
        View sp = new View(this); btns.addView(sp, new LinearLayout.LayoutParams(Theme.dpi(this, 8), 1));
        TextView reset = Theme.ghostButton(this, "恢复默认", Theme.TXT_DIM, v -> {
            personaInput.setText(Store.PERSONA_DEFAULT);
            if (statusTv.getParent() != null) statusTv.setText("已填回默认，保存后生效");
        });
        btns.addView(reset);
        c.addView(btns);
        c.addView(statusTv);
        addCard(b, c);
        addCard(b, noteCard("人设作为系统提示的第一段注入每次对话；聊天模式与工作模式共用同一人设，但记忆互不互通。"));
        addCard(b, personaPreviewCard());
        return p;
    }

    private LinearLayout personaPreviewCard() {
        LinearLayout dc = cardView();
        dc.setTag("personaPreview");
        dc.addView(label("当前生效", Theme.TXT_DIM));
        dc.addView(desc(Store.persona(this)));
        return dc;
    }

    private void rebuildPersonaPreview(LinearLayout body) {
        for (int i = 0; i < body.getChildCount(); i++) {
            View ch = body.getChildAt(i);
            if ("personaPreview".equals(ch.getTag()) && ch instanceof LinearLayout) {
                LinearLayout dc = (LinearLayout) ch;
                dc.removeAllViews();
                dc.addView(label("当前生效", Theme.TXT_DIM));
                dc.addView(desc(Store.persona(this)));
                return;
            }
        }
    }

// ---------------- 模型与 API ----------------
    private void reloadModelPage(View page) {
        closePage(page);
        openPage("model");
    }

    private String briefUrl(String u) {
        if (u == null) return "";
        String s = u.replace("https://", "").replace("http://", "");
        return s.length() > 36 ? s.substring(0, 34) + "…" : s;
    }

    private void showProviderDialog(JSONObject existing, View page) {
        final boolean edit = existing != null;
        final String editId = edit ? existing.optString("id") : "";
        final boolean hasSavedKey = edit && Store.providerHasKey(this, editId);
        LinearLayout box = Theme.col(this);
        box.setPadding(Theme.dpi(this, 18), Theme.dpi(this, 8), Theme.dpi(this, 18), Theme.dpi(this, 4));
        box.addView(label("名称", Theme.TXT_DIM));
        EditText fName = field("例如 硅基流动 / OpenRouter / 本地模型", edit ? existing.optString("name") : "", false);
        box.addView(fName);
        box.addView(Theme.space(this, 8));
        box.addView(label("接口地址 Base URL", Theme.TXT_DIM));
        EditText fBase = field("https://api.siliconflow.cn/v1", edit ? existing.optString("baseUrl") : "", false);
        fBase.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(fBase);
        box.addView(Theme.space(this, 8));
        box.addView(label("API Key（本地无鉴权服务可留空）", Theme.TXT_DIM));
        EditText fKey = field(hasSavedKey ? "已保存，留空不修改；填入新 Key 则覆盖" : "sk-…（可留空）", "", false);
        fKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(fKey);
        final Switch fClear;
        if (hasSavedKey) {
            box.addView(Theme.space(this, 4));
            fClear = new Switch(this);
            fClear.setText("清除已保存的 Key（改为无鉴权调用）");
            fClear.setTextSize(12.5f);
            fClear.setTextColor(Theme.TXT_DIM);
            fClear.setPadding(Theme.dpi(this, 2), Theme.dpi(this, 4), 0, Theme.dpi(this, 2));
            box.addView(fClear);
        } else {
            fClear = null;
        }
        box.addView(Theme.space(this, 8));
        box.addView(label("模型名称", Theme.TXT_DIM));
        EditText fModel = field("模型 ID，例如 Qwen/Qwen2.5-72B-Instruct", edit ? existing.optString("model") : "", false);
        box.addView(fModel);
        box.addView(Theme.space(this, 8));
        box.addView(label("审核模型（可空）", Theme.TXT_DIM));
        EditText fReview = field("留空=与主模型相同；自动审核时使用", edit ? existing.optString("reviewModel") : "", false);
        box.addView(fReview);
        box.addView(Theme.space(this, 8));
        box.addView(label("额外请求头 JSON（可选）", Theme.TXT_DIM));
        EditText fHeaders = field("例如 {\"X-Title\":\"486\"}", edit ? existing.optString("extraHeaders") : "", false);
        box.addView(fHeaders);
        box.addView(Theme.space(this, 8));
        box.addView(desc("支持任何 OpenAI 兼容 Chat Completions（SSE 流式 + function calling 工具）的服务商。Base URL 填 https://host/v1 或完整 .../chat/completions 均可；Key 仅保存在本机，不写入日志或界面。\n"
                + "Key 留空可用于 localhost/局域网无鉴权自建服务；http:// 为明文传输，仅建议用于本机或可信局域网，且禁止携带凭据。"));
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        final AlertDialog d = new AlertDialog.Builder(this, Theme.dialogTheme())
                .setTitle(edit ? "编辑服务商" : "新增自定义服务商")
                .setView(sv)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        d.show();
        tintDialog(d);
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                boolean clearKey = fClear != null && fClear.isChecked() && fKey.getText().toString().trim().isEmpty();
                Store.saveCustomProvider(this, editId,
                        fName.getText().toString(), fBase.getText().toString(), fKey.getText().toString(),
                        fModel.getText().toString(), fReview.getText().toString(), fHeaders.getText().toString(), clearKey);
                Store.audit(this, "sys", (edit ? "编辑" : "新增") + "自定义服务商 " + fName.getText().toString().trim());
                d.dismiss();
                toast("已保存服务商，点击卡片可切换");
                reloadModelPage(page);
            } catch (Exception ex) {
                toast(ex.getMessage() == null ? "保存失败" : ex.getMessage());
            }
        });
    }

    private View pageModel() {
        final LinearLayout p = basePage("模型与 API", "服务商 · 模型 · 密钥");
        LinearLayout b = body(p);
        final JSONArray list = Store.providerList(this);
        final String activeId = Store.activeProviderId(this);
        final JSONObject active = Store.activeProvider(this);
        final boolean official = Store.isOfficialProvider(active);
        final String activeModel = active.optString("model", Store.MODEL_FLASH);
        final String activeBase = active.optString("baseUrl", "");
        final String activeName = active.optString("name", "DeepSeek 官方");
        final boolean hasKey = !active.optString("apiKey", "").trim().isEmpty();

        // ---- 当前服务商 ----
        LinearLayout c0 = cardView();
        c0.addView(label("当前服务商", Theme.TXT_DIM));
        c0.addView(Theme.space(this, 5));
        c0.addView(Theme.tvBold(this, activeName, 16, Theme.TXT));
        TextView sub = Theme.tv(this, activeModel + " · " + briefUrl(activeBase), 11.5f, Theme.TXT_DIM);
        sub.setPadding(0, Theme.dpi(this, 4), 0, 0);
        c0.addView(sub);
        TextView stateLine = Theme.tv(this, (official
                ? (hasKey ? "Key 已保存" : "Key 未设置")
                : (hasKey ? "Key 已保存" : "Key 未设置（可空）"))
                + (official ? " · 官方 DeepSeek 服务端联网工具" : " · OpenAI 兼容接口"), 11.5f,
                (hasKey || !official) ? Theme.ACCENT2 : Theme.T2);
        stateLine.setPadding(0, Theme.dpi(this, 5), 0, 0);
        c0.addView(stateLine);
        addCard(b, c0);

        // ---- 服务商列表 ----
        LinearLayout c1 = cardView();
        c1.addView(label("服务商列表", Theme.TXT_DIM));
        for (int i = 0; i < list.length(); i++) {
            final JSONObject pr = list.optJSONObject(i);
            if (pr == null) continue;
            final String pid = pr.optString("id");
            final boolean cur = pid.equals(activeId);
            final boolean isCustom = pr.optBoolean("custom", false);
            LinearLayout row = Theme.row(this);
            row.setPadding(Theme.dpi(this, 12), Theme.dpi(this, 11), Theme.dpi(this, 12), Theme.dpi(this, 11));
            LinearLayout cc = Theme.col(this);
            cc.addView(Theme.tvBold(this, pr.optString("name", "服务商"), 13.5f, Theme.TXT));
            TextView bd = Theme.tv(this, pr.optString("model", "") + " · " + briefUrl(pr.optString("baseUrl", "")), 11, Theme.TXT_DIM);
            bd.setPadding(0, Theme.dpi(this, 3), 0, 0);
            cc.addView(bd);
            row.addView(cc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(Theme.tag(this, cur ? "当前" : "切换", cur ? Theme.ACCENT2 : Theme.TXT_DIM));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.topMargin = Theme.dpi(this, 8);
            row.setBackground(Theme.roundStroke(cur ? Theme.alpha(Theme.ACCENT, 0.08f) : Theme.SURFACE2,
                    cur ? Theme.alpha(Theme.ACCENT, 0.45f) : Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 10)));
            row.setClickable(true);
            row.setOnClickListener(v -> {
                if (cur) return;
                Store.setActiveProviderId(this, pid);
                Store.audit(this, "sys", "切换服务商为 " + pr.optString("name") + " · " + pr.optString("model"));
                subTv.setText(Store.providerSummary(this));
                toast("已切换到 " + pr.optString("name"));
                reloadModelPage(p);
            });
            c1.addView(row, rp);
            if (isCustom) {
                LinearLayout ops = Theme.row(this);
                ops.setGravity(Gravity.END);
                TextView ed = Theme.tag(this, "编辑", Theme.ACCENT2);
                ed.setClickable(true);
                ed.setPadding(Theme.dpi(this, 10), Theme.dpi(this, 4), Theme.dpi(this, 10), Theme.dpi(this, 4));
                ed.setOnClickListener(v -> showProviderDialog(pr, p));
                TextView del = Theme.tag(this, "删除", Theme.T2);
                del.setClickable(true);
                del.setPadding(Theme.dpi(this, 10), Theme.dpi(this, 4), Theme.dpi(this, 10), Theme.dpi(this, 4));
                del.setOnClickListener(v -> {
                    AlertDialog dd = new AlertDialog.Builder(this, Theme.dialogTheme())
                            .setTitle("删除服务商「" + pr.optString("name") + "」？")
                            .setMessage("只删除本机保存的服务商配置，不影响远端账号。"
                                    + (cur ? "\n这是当前服务商，删除后会切回 DeepSeek 官方。" : ""))
                            .setPositiveButton("删除", (d2, w) -> {
                                Store.deleteCustomProvider(this, pid);
                                Store.audit(this, "sys", "删除自定义服务商 " + pr.optString("name"));
                                subTv.setText(Store.providerSummary(this));
                                toast("已删除");
                                reloadModelPage(p);
                            })
                            .setNegativeButton("取消", null)
                            .create();
                    dd.show();
                    tintDialog(dd);
                });
                ops.addView(ed);
                ops.addView(Theme.hspace(this, 8));
                ops.addView(del);
                c1.addView(ops);
            }
        }
        c1.addView(Theme.space(this, 10));
        TextView addBtn = Theme.ghostButton(this, "新增自定义服务商（OpenAI 兼容）", Theme.ACCENT, v -> showProviderDialog(null, p));
        addBtn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c1.addView(addBtn);
        addCard(b, c1);

        // ---- 编辑当前服务商 ----
        LinearLayout c = cardView();
        c.addView(label("编辑当前服务商 · " + activeName, Theme.TXT_DIM));
        if (official) {
            c.addView(Theme.space(this, 6));
            c.addView(label("DeepSeek API Key", Theme.TXT_DIM));
            c.addView(Theme.space(this, 6));
            final EditText keyInput = field(hasKey ? "已保存，留空不修改" : "sk-…", "", false);
            keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            c.addView(keyInput);
            c.addView(Theme.space(this, 14));
            c.addView(label("模型", Theme.TXT_DIM));
            c.addView(Theme.space(this, 6));
            final String[] sel = {activeModel};
            LinearLayout opts = Theme.col(this);
            String[][] models = {
                    {Store.MODEL_FLASH, "deepseek-flash", "快速、便宜，日常聊天和普通任务首选；支持官方服务端联网搜索"},
                    {Store.MODEL_PRO, "deepseek-v4-pro", "更强的推理与复杂任务，额度消耗更高（不使用官方服务端联网工具）"},
            };
            final TextView[] tags = new TextView[2];
            for (int i = 0; i < models.length; i++) {
                final String mid = models[i][0];
                LinearLayout row = Theme.row(this);
                row.setPadding(Theme.dpi(this, 12), Theme.dpi(this, 12), Theme.dpi(this, 12), Theme.dpi(this, 12));
                LinearLayout cc = Theme.col(this);
                cc.addView(Theme.mono(this, models[i][1], 13.5f, Theme.TXT));
                TextView d = Theme.tv(this, models[i][2], 11.5f, Theme.TXT_DIM);
                d.setPadding(0, Theme.dpi(this, 3), 0, 0);
                cc.addView(d);
                row.addView(cc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView chk = Theme.tag(this, mid.equals(sel[0]) ? "当前" : "选择", mid.equals(sel[0]) ? Theme.ACCENT2 : Theme.TXT_DIM);
                row.addView(chk);
                tags[i] = chk;
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rp.topMargin = Theme.dpi(this, 8);
                row.setBackground(Theme.roundStroke(mid.equals(sel[0]) ? Theme.alpha(Theme.ACCENT, 0.08f) : Theme.SURFACE2,
                        mid.equals(sel[0]) ? Theme.alpha(Theme.ACCENT, 0.45f) : Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 10)));
                row.setClickable(true);
                row.setOnClickListener(v -> {
                    sel[0] = mid;
                    for (int k = 0; k < 2; k++) {
                        boolean on = models[k][0].equals(sel[0]);
                        tags[k].setText(on ? "当前" : "选择");
                        tags[k].setTextColor(on ? Theme.ACCENT2 : Theme.TXT_DIM);
                        tags[k].setBackground(Theme.roundStroke(on ? Theme.alpha(Theme.ACCENT2, 0.12f) : Theme.alpha(Theme.TXT, 0.05f),
                                on ? Theme.alpha(Theme.ACCENT2, 0.30f) : Theme.alpha(Theme.TXT, 0.18f), Theme.dpi(this, 1), Theme.dp(this, 6)));
                        ViewGroup parent = (ViewGroup) tags[k].getParent();
                        parent.setBackground(Theme.roundStroke(on ? Theme.alpha(Theme.ACCENT, 0.08f) : Theme.SURFACE2,
                                on ? Theme.alpha(Theme.ACCENT, 0.45f) : Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 10)));
                    }
                });
                opts.addView(row, rp);
            }
            c.addView(opts);
            c.addView(Theme.space(this, 14));
            final TextView statusTv = Theme.tv(this, "", 12, Theme.ACCENT2);
            statusTv.setPadding(0, Theme.dpi(this, 8), 0, Theme.dpi(this, 2));
            final int[] probeSeq = {0};
            TextView saveBtn = Theme.button(this, "保存设置", Theme.ACCENT, v -> {
                String k = keyInput.getText().toString().trim();
                if (!k.isEmpty()) {
                    Store.setApiKey(this, k);
                }
                Store.setModel(this, sel[0]);
                Store.audit(this, "sys", "修改 DeepSeek 官方模型为 " + sel[0]);
                if (statusTv.getParent() != null) {
                    statusTv.setText("已保存：模型 " + sel[0] + "，Key " + (Store.apiKey(this).isEmpty() ? "未设置" : "已保存"));
                }
                keyInput.setText("");
                keyInput.setHint(Store.apiKey(this).isEmpty() ? "sk-…" : "已保存，留空不修改");
                subTv.setText(Store.providerSummary(this));
                toast("已保存");
            });
            saveBtn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            c.addView(saveBtn);
            c.addView(statusTv);
            TextView probe = Theme.ghostButton(this, "测试连接（GET /models，不消耗 token）", Theme.TXT_DIM, v -> {
                String k = keyInput.getText().toString().trim();
                if (k.isEmpty()) k = Store.apiKey(this);
                final String keyForTest = k;
                final int mySeq = ++probeSeq[0];
                if (statusTv.getParent() == null) return;
                statusTv.setText("正在测试连接…");
                new Thread(() -> {
                    String r = Store.probeProvider("DeepSeek 官方", Store.DEEPSEEK_BASE, keyForTest, "");
                    ui.post(() -> {
                        if (mySeq != probeSeq[0]) return;
                        if (statusTv.getParent() != null) statusTv.setText(r);
                    });
                }, "probe-official").start();
            });
            probe.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            c.addView(probe);
        } else {
            c.addView(Theme.space(this, 6));
            c.addView(desc("当前为自定义 OpenAI 兼容服务商。接口地址、API Key（可留空或清除）、模型、审核模型与额外请求头统一在编辑弹窗中修改，避免两处表单状态不一致。"
                    + (hasKey ? "\n当前 Key 状态：已保存。" : "\n当前 Key 状态：未设置（将以无鉴权方式请求）。")));
            c.addView(Theme.space(this, 12));
            TextView editBtn = Theme.button(this, "编辑当前服务商", Theme.ACCENT, v -> showProviderDialog(active, p));
            editBtn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            c.addView(editBtn);
            c.addView(Theme.space(this, 8));
            final TextView statusTv = Theme.tv(this, "", 12, Theme.ACCENT2);
            statusTv.setPadding(0, Theme.dpi(this, 4), 0, Theme.dpi(this, 2));
            final int[] probeSeq = {0};
            TextView probe = Theme.ghostButton(this, "测试连接（GET /models，不消耗 token）", Theme.TXT_DIM, v -> {
                final String keyForTest = Store.providerKey(this, activeId);
                final String baseForTest = active.optString("baseUrl", "");
                final String nameForTest = active.optString("name", "");
                final String headersForTest = active.optString("extraHeaders", "");
                final int mySeq = ++probeSeq[0];
                if (statusTv.getParent() == null) return;
                statusTv.setText("正在测试连接…");
                new Thread(() -> {
                    String r = Store.probeProvider(nameForTest, baseForTest, keyForTest, headersForTest);
                    ui.post(() -> {
                        if (mySeq != probeSeq[0]) return;
                        if (statusTv.getParent() != null) statusTv.setText(r);
                    });
                }, "probe-custom").start();
            });
            probe.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            c.addView(probe);
            c.addView(statusTv);
        }
        addCard(b, c);

        addCard(b, noteCard("DeepSeek 官方：Base URL 为 https://api.deepseek.com，可使用 deepseek-flash 与 deepseek-v4-pro；只有官方 + deepseek-flash 会启用 deepseek_web_search / deepseek_read_url 服务端联网工具。官方服务商必须设置 Key。\n"
                + "自定义服务商：需兼容 OpenAI 的 Chat Completions（流式 SSE 与 function calling 工具调用）。Base URL 填 https://host/v1、https://host 或完整的 .../chat/completions 均可；Key 可留空（适用于本机/局域网无鉴权服务），已保存的 Key 可随时用开关清除。\n"
                + "Key 仅以异或 + Base64 保存在本机，不写入日志或界面；Base URL 支持 http:// 但属于明文传输，仅建议用于本机/局域网自建服务，请勿把带 Key 的公网 http 地址填进来（http_request 工具对公网明文 http 携带凭据会直接拒绝）。\n"
                + "切换服务商后，聊天、语音、工作总结、上下文压缩、自动审核都会使用当前服务商的接口地址、Key 与模型；审核模型可在自定义服务商里单独指定（留空=同主模型）。"));
        return p;
    }

    // ---------------- 审核记录统计 ----------------
    private int[] reviewCounts() {
        // 0 allow · 1 deny · 2 fallback · 3 hard_deny · 4 delegate · 5 human_allow · 6 human_deny
        int[] c = new int[7];
        JSONArray arr = Store.reviews(this);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String d = o.optString("decision", "");
            switch (d) {
                case "allow": c[0]++; break;
                case "deny": c[1]++; break;
                case "fallback": c[2]++; break;
                case "hard_deny": c[3]++; break;
                case "delegate": c[4]++; break;
                case "human_allow": c[5]++; break;
                case "human_deny": c[6]++; break;
                default: break;
            }
        }
        return c;
    }

    private String reviewSummary() {
        int[] c = reviewCounts();
        int autoTotal = c[0] + c[1] + c[2] + c[3] + c[4];
        int humanTotal = c[5] + c[6];
        if (autoTotal + humanTotal == 0) return "暂无记录 · 自动审核 " + (Store.autoReview(this) ? "已开启" : "未开启");
        StringBuilder sb = new StringBuilder();
        sb.append("自动审核 ").append(Store.autoReview(this) ? "开" : "关").append(" · 通过 ").append(c[0])
                .append(" · 拒绝 ").append(c[1]).append(" · 失败关闭 ").append(c[2]);
        if (c[3] > 0) sb.append(" · 硬禁止 ").append(c[3]);
        if (humanTotal > 0) sb.append(" · 人工 ").append(humanTotal);
        return sb.toString();
    }

    private String reviewDecisionName(String d) {
        switch (d) {
            case "allow": return "通过";
            case "deny": return "拒绝";
            case "fallback": return "失败关闭";
            case "hard_deny": return "硬禁止";
            case "delegate": return "转人工";
            case "human_allow": return "人工通过";
            case "human_deny": return "人工取消";
            default: return d;
        }
    }

    private int reviewDecisionColor(String d) {
        switch (d) {
            case "allow": case "human_allow": return Theme.T0;
            case "deny": return Theme.WARN;
            case "fallback": case "hard_deny": return Theme.T3;
            case "delegate": return Theme.ACCENT;
            case "human_deny": return Theme.TXT_DIM;
            default: return Theme.TXT_DIM;
        }
    }

    private View pageReviews() {
        LinearLayout p = basePage("审核记录", "敏感操作审批台账 · 最近 80 条 · 已脱敏");
        LinearLayout b = body(p);
        int[] c = reviewCounts();

        LinearLayout stat = cardView();
        stat.addView(label("自动审核", Theme.TXT_DIM));
        stat.addView(desc((Store.autoReview(this) ? "已开启" : "未开启（当前人工确认）") + " · 审核模型 " + Review.modelLabel(this)));
        stat.addView(Theme.space(this, 10));
        LinearLayout grid = Theme.row(this);
        String[] labels = {"通过", "拒绝", "失败关闭", "硬禁止"};
        int[] vals = {c[0], c[1], c[2], c[3]};
        int[] cols = {Theme.T0, Theme.WARN, Theme.T3, Theme.T3};
        for (int i = 0; i < 4; i++) {
            LinearLayout cell = Theme.col(this);
            cell.setGravity(Gravity.CENTER);
            TextView num = Theme.mono(this, String.valueOf(vals[i]), 19, vals[i] > 0 ? cols[i] : Theme.TXT_FAINT);
            cell.addView(num);
            cell.addView(Theme.tv(this, labels[i], 10.5f, Theme.TXT_DIM));
            grid.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        stat.addView(grid);
        stat.addView(Theme.space(this, 8));
        stat.addView(desc("人工审批 " + (c[4] + c[5] + c[6]) + " 次（通过 " + c[5] + " · 取消 " + c[6] + " · 熔断转人工 " + c[4] + "）。\n"
                + "自动审核只在主页权限为「敏感」或「Root」且审批方式选「自动审核」时生效；聊天模式与基础权限不会触发。"));
        addCard(b, stat);

        if (!Store.autoReview(this)) {
            addCard(b, noteCard("当前审批方式为人工确认。可在主页权限条右侧点「自动审核」开启第二模型审查。"));
        }

        JSONArray arr = Store.reviews(this);
        if (arr.length() == 0) {
            LinearLayout em = cardView();
            em.addView(desc("还没有审核记录。敏感操作（发短信 / 直接拨号 / 删除文件）触发人工确认或自动审核后会记录在这里。"));
            addCard(b, em);
        } else {
            LinearLayout list = cardView();
            list.addView(label("最近裁决", Theme.TXT_DIM));
            SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
            SimpleDateFormat f2 = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String d = o.optString("decision");
                if (i > 0) list.addView(Theme.divider(this));
                LinearLayout head = Theme.row(this);
                head.setPadding(0, Theme.dpi(this, 9), 0, 0);
                TextView tool = Theme.mono(this, o.optString("tool"), 12.5f, Theme.TXT);
                head.addView(tool, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                head.addView(Theme.tag(this, reviewDecisionName(d), reviewDecisionColor(d)));
                list.addView(head);
                String meta = f.format(new Date(o.optLong("t"))) + "  ·  " + ("human".equals(o.optString("model")) ? "人工" : o.optString("model"))
                        + (o.optLong("ms") > 0 ? "  ·  " + o.optLong("ms") + "ms" : "")
                        + (o.optString("risk").isEmpty() ? "" : "  ·  风险 " + o.optString("risk"));
                TextView mt = Theme.mono(this, meta, 10, Theme.TXT_FAINT);
                mt.setPadding(0, Theme.dpi(this, 3), 0, 0);
                list.addView(mt);
                TextView rs = Theme.tv(this, "理由：" + o.optString("reason"), 12, Theme.TXT_DIM);
                rs.setLineSpacing(Theme.dp(this, 2), 1f);
                rs.setPadding(0, Theme.dpi(this, 3), 0, 0);
                list.addView(rs);
                if (!o.optString("args").isEmpty()) {
                    TextView ag = Theme.mono(this, o.optString("args"), 10, Theme.TXT_FAINT);
                    ag.setPadding(0, Theme.dpi(this, 3), 0, Theme.dpi(this, 2));
                    ag.setMaxLines(2);
                    ag.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    list.addView(ag);
                }
            }
            addCard(b, list);
            TextView clear = Theme.ghostButton(this, "清空审核记录", Theme.DANGER, v -> {
                AlertDialog ad = new AlertDialog.Builder(this, Theme.dialogTheme()).setTitle("清空审核记录？")
                        .setMessage("只清空审核台账 reviews.json，不影响审计日志。")
                        .setPositiveButton("清空", (d, w) -> {
                            Store.clearReviews(this);
                            Store.audit(this, "sys", "清空审核记录");
                            closePage(p);
                            openPage("reviews");
                        }).setNegativeButton("取消", null).create();
                ad.show();
                tintDialog(ad);
            });
            clear.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            b.addView(clear);
        }
        return p;
    }

    // ---------------- 语音与唤醒 ----------------
    private View pageSpeech() {
        LinearLayout p = basePage("语音与唤醒", "本地离线唤醒 + 本地流式识别");
        LinearLayout b = body(p);

        LinearLayout c1 = cardView();
        c1.addView(label("唤醒", Theme.TXT_DIM));
        final TextView statusTv = Theme.tv(this, kwsStatusText(), 12, Theme.TXT_DIM);
        statusTv.setLineSpacing(Theme.dp(this, 2.5f), 1f);
        statusTv.setTypeface(Theme.MONO);
        statusTv.setTextSize(11f);
        kwsSwLocal = sw(Store.kwsOn(this));
        kwsSwLocal.setOnCheckedChangeListener((btn, v) -> {
            Store.setKwsOn(this, v);
            if (v) startKwsIfNeeded(); else WakeKwsService.stop(this);
            if (statusTv.getParent() != null) statusTv.setText("已" + (v ? "开启" : "关闭") + "语音唤醒");
        });
        c1.addView(rowSwitch("语音唤醒", "唤醒词「" + Kws.WAKE_WORD + "」，不需要 Root", kwsSwLocal));
        c1.addView(Theme.divider(this));
        soundSwLocal = sw(Store.wakeSound(this));
        soundSwLocal.setOnCheckedChangeListener((btn, v) -> Store.setWakeSound(this, v));
        c1.addView(rowSwitch("唤醒提示音", "很轻的提示音；媒体静音时无声", soundSwLocal));
        c1.addView(Theme.divider(this));
        vibSwLocal = sw(Store.wakeVibrate(this));
        vibSwLocal.setOnCheckedChangeListener((btn, v) -> Store.setWakeVibrate(this, v));
        c1.addView(rowSwitch("唤醒震动", "唤醒时轻震一次 120ms", vibSwLocal));
        c1.addView(Theme.space(this, 10));
        c1.addView(statusTv);
        c1.addView(Theme.space(this, 12));
        LinearLayout r1 = Theme.row(this);
        TextView restart = Theme.button(this, "重启唤醒服务", Theme.ACCENT, v -> {
            if (statusTv.getParent() == null) return;
            WakeKwsService.stop(this);
            statusTv.setText("正在重启唤醒监听…");
            ui.postDelayed(() -> {
                if (statusTv.getParent() == null) return;
                startKwsIfNeeded();
                ui.postDelayed(() -> { if (statusTv.getParent() != null) statusTv.setText(kwsStatusText()); }, 1200);
            }, 400);
        });
        restart.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(restart);
        View g1 = new View(this); g1.setLayoutParams(new LinearLayout.LayoutParams(Theme.dpi(this, 8), 1)); r1.addView(g1);
        TextView sim = Theme.ghostButton(this, "模拟唤醒", Theme.TXT, v -> {
            try { startActivity(new Intent(this, WakeActivity.class).putExtra("src", "voice")); } catch (Throwable ignored) {}
        });
        sim.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(sim);
        c1.addView(r1);
        c1.addView(Theme.space(this, 8));
        TextView kwsTest = Theme.ghostButton(this, "KWS 音频自检（播放测试音）", Theme.TXT_DIM, v -> {
            java.io.File f = new java.io.File(new java.io.File(getExternalFilesDir(null), "kws"), "test_wake.mp3");
            if (!f.exists()) { toast("未找到测试音频 kws/test_wake.mp3"); return; }
            if (statusTv.getParent() != null) statusTv.setText("正在播放测试音，识别到唤醒词后应自动弹出语音面板…");
            try {
                Kws.paused = false;
                android.media.MediaPlayer mp = new android.media.MediaPlayer();
                mp.setDataSource(f.getAbsolutePath());
                mp.setVolume(1f, 1f);
                mp.prepare();
                mp.start();
            } catch (Throwable t) { toast("播放失败：" + t); }
        });
        kwsTest.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c1.addView(kwsTest);
        addCard(b, c1);

        LinearLayout c2 = cardView();
        c2.addView(label("语音识别（STT）", Theme.TXT_DIM));
        c2.addView(Theme.space(this, 6));
        TextView sttStatus = Theme.tv(this, sttInfo(), 11.5f, Theme.TXT_DIM);
        sttStatus.setTypeface(Theme.MONO);
        sttStatus.setLineSpacing(Theme.dp(this, 2.5f), 1f);
        c2.addView(sttStatus);
        c2.addView(Theme.space(this, 8));
        c2.addView(desc("流式 Zipformer 中文模型：边说边出字，停顿自动断句；回答后极简 TTS 朗读要点（最多 180 字，其余请看屏幕），朗读结束进入 5 秒追问，8 秒无语音自动退出。"));
        c2.addView(Theme.space(this, 10));
        TextView sttTest = Theme.ghostButton(this, "STT 离线自检（测试录音）", Theme.TXT, v -> {
            sttStatus.setText("正在加载模型并识别 test_0.wav …");
            new Thread(() -> {
                Stt st = Stt.shared(this);
                String out;
                if (st == null) out = "失败：模型加载失败 " + Stt.lastError;
                else {
                    try {
                        java.io.File wav = new java.io.File(Stt.findModelDir(this), "test_0.wav");
                        if (!wav.exists()) {
                            java.io.File d = new java.io.File(getExternalFilesDir(null), "stt");
                            wav = new java.io.File(d, "test_0.wav");
                        }
                        long t0 = System.currentTimeMillis();
                        String text = st.decodeWav(wav);
                        out = "耗时 " + (System.currentTimeMillis() - t0) + "ms\n" + text;
                    } catch (Throwable t) {
                        out = "失败：" + t.getClass().getSimpleName() + " " + t.getMessage();
                    }
                }
                final String fin = out;
                ui.post(() -> { if (sttStatus.getParent() != null) sttStatus.setText(fin); });
            }, "stt-test").start();
        });
        sttTest.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c2.addView(sttTest);
        addCard(b, c2);
        addCard(b, noteCard("电源键长按唤醒走 Root 接管，在「设置 → 高级与维护」里开关；语音唤醒完全不依赖 Root，重启后也能用。"));
        return p;
    }

    private Switch kwsSwLocal, soundSwLocal, vibSwLocal;

    private String kwsStatusText() {
        java.io.File dir = Kws.modelDir(this);
        StringBuilder sb = new StringBuilder();
        sb.append("服务    ").append(WakeKwsService.alive ? Kws.lastState : "未运行");
        sb.append("\n唤醒词  ").append(Kws.WAKE_WORD);
        sb.append("\n模型    ").append(dir == null ? "未找到" : dir.getName());
        if (Kws.lastError != null && !Kws.lastError.isEmpty()) sb.append("\n错误    ").append(Kws.lastError);
        return sb.toString();
    }

    private String sttInfo() {
        java.io.File d = Stt.findModelDir(this);
        if (d == null) return "模型：未找到";
        java.io.File e = null;
        java.io.File[] fs = d.listFiles();
        if (fs != null) for (java.io.File f : fs) if (f.getName().startsWith("encoder") && f.getName().endsWith(".onnx")) e = f;
        return "模型  " + d.getName() + "\n编码器  " + (e == null ? "?" : e.getName() + "（" + (e.length() / 1048576) + "MB）");
    }

    // ---------------- 权限与审核 ----------------
    private View pagePerm() {
        LinearLayout p = basePage("权限与审核", "基础 / 敏感 / Root · 自动审核 · 可恢复 · 审计");
        LinearLayout b = body(p);

        LinearLayout c0 = cardView();
        c0.addView(label("权限三档（原只读 + 普通已合并为基础）", Theme.TXT_DIM));
        String[][] legend = {
                {"基础", "查时间 / 电量 / 天气 / 设备信息 / 记忆；打开应用、拨号盘、短信草稿、手电筒、音量、媒体、闹钟。直接执行，无需审批。聊天模式只用这一档。"},
                {"敏感", "发短信、直接拨号、写入/删除/移动/复制文件、发送 POST/PUT/PATCH/DELETE 或带鉴权头的 HTTP 请求、ui_action 点击/输入/滑动等界面写操作、ui_macro 屏幕宏。仅工作模式；执行前由你人工确认，或由第二模型自动审核。"},
                {"Root", "CPU 调频 / 调速器、清系统缓存。仅工作模式且切到 Root 档；改前自动存原值，可单项或全部恢复。"},
        };
        int[] lvls = {0, 1, 2};
        for (int i = 0; i < legend.length; i++) {
            int color = Theme.levelColor(lvls[i]);
            LinearLayout row = Theme.row(this);
            row.setPadding(0, Theme.dpi(this, 7), 0, Theme.dpi(this, 7));
            TextView tag = Theme.tag(this, legend[i][0], color);
            tag.setGravity(Gravity.CENTER);
            tag.setLayoutParams(new LinearLayout.LayoutParams(Theme.dpi(this, 44), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(tag);
            LinearLayout cc = Theme.col(this);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cp.leftMargin = Theme.dpi(this, 10);
            TextView d = Theme.tv(this, legend[i][1], 11.5f, Theme.TXT_DIM);
            d.setLineSpacing(Theme.dp(this, 2), 1f);
            cc.addView(d);
            row.addView(cc, cp);
            c0.addView(row);
        }
        addCard(b, c0);

        // ---- 当前生效 ----
        final boolean work = "work".equals(mode);
        final int lvl = work ? Store.permLevel(this) : Store.PERM_BASIC;
        boolean auto = Store.autoReview(this);
        LinearLayout c1 = cardView();
        c1.addView(label("当前生效", Theme.TXT_DIM));
        String state = (work ? "工作模式" : "聊天模式") + " · " + Tools.levelNameOf(lvl) + "权限"
                + (lvl > 0 ? (" · 审批：" + (auto ? "第二模型自动审核（" + Review.resolveModel(this) + "）" : "人工确认")) : " · 无需审批");
        c1.addView(desc(state));
        c1.addView(Theme.space(this, 8));
        LinearLayout tagRow = Theme.row(this);
        for (int i = 0; i < 3; i++) {
            boolean on = i == lvl;
            int color = Theme.levelColor(i);
            TextView t = Theme.tag(this, Tools.levelNameOf(i), on ? color : Theme.TXT_FAINT);
            t.setAlpha(on ? 1f : 0.55f);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.rightMargin = Theme.dpi(this, 6);
            tagRow.addView(t, tp);
        }
        c1.addView(tagRow);
        c1.addView(Theme.space(this, 10));
        TextView homeBtn = Theme.button(this, "回主页切换权限", Theme.ACCENT, v -> backToHome());
        homeBtn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c1.addView(homeBtn);
        c1.addView(Theme.space(this, 8));
        c1.addView(desc("权限档位与审批方式都在主页权限条：一点即切。聊天模式自动只用基础权限；从聊天点「敏感 / Root」会自动切到工作模式；切回聊天会自动降回基础。"));
        addCard(b, c1);

        // ---- Root 改动记录（放到页面前部，一键恢复一眼可见；任何权限档位都可恢复） ----
        LinearLayout c4 = cardView();
        c4.addView(label("Root 改动记录", Theme.TXT_DIM));
        rebuildChanges(c4);
        addCard(b, c4);

        // ---- 自动审核 ----
        LinearLayout c2 = cardView();
        c2.addView(label("自动权限审核 · 第二模型审查", Theme.TXT_DIM));
        c2.addView(Theme.space(this, 6));
        Switch arSw = sw(Store.autoReview(this));
        final TextView auditStatusTv = Theme.tv(this, "", 12, Theme.ACCENT2);
        arSw.setOnCheckedChangeListener((btn, v) -> {
            Store.setAutoReview(this, v);
            Store.audit(this, "sys", "自动审核 " + (v ? "开启（" + Review.resolveModel(this) + "）" : "关闭"));
            if (auditStatusTv.getParent() != null) auditStatusTv.setText(v
                    ? "已开启：工作模式下敏感操作由 " + Review.resolveModel(this) + " 只读审查"
                    : "已关闭：敏感操作改由你人工确认");
            updateStatus();
        });
        c2.addView(rowSwitch("自动审核敏感操作", "关闭时敏感操作弹人工确认窗；开启后由第二个模型裁决", arSw));
        c2.addView(auditStatusTv);
        c2.addView(Theme.divider(this));
        c2.addView(Theme.space(this, 8));
        c2.addView(label("审核模型", Theme.TXT_DIM));
        c2.addView(Theme.space(this, 6));
        final TextView reviewModelTv = Theme.tv(this, "当前审核模型：" + Review.modelLabel(this), 11.5f, Theme.TXT_DIM);
        reviewModelTv.setTypeface(Theme.MONO);
        c2.addView(reviewModelTv);
        c2.addView(Theme.space(this, 8));
        if (Store.isOfficialProvider(Store.activeProvider(this))) {
            String[] rv = {"auto", Store.MODEL_FLASH, Store.MODEL_PRO};
            String[] rn = {"自动互补", "flash", "v4-pro"};
            final TextView[] rtags = new TextView[3];
            LinearLayout rrow = Theme.row(this);
            for (int i = 0; i < rv.length; i++) {
                final String v = rv[i];
                TextView t = Theme.tvBold(this, rn[i], 11, Theme.TXT_DIM);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setIncludeFontPadding(false);
                t.setPadding(Theme.dpi(this, 4), Theme.dpi(this, 8), Theme.dpi(this, 4), Theme.dpi(this, 8));
                t.setClickable(true);
                rtags[i] = t;
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i > 0) rp.leftMargin = Theme.dpi(this, 6);
                rrow.addView(t, rp);
                t.setOnClickListener(v2 -> {
                    Store.setReviewModelPref(this, v);
                    Store.audit(this, "sys", "审核模型：" + v);
                    styleReviewChips(rtags, v);
                    if (reviewModelTv.getParent() != null) reviewModelTv.setText("当前审核模型：" + Review.modelLabel(this));
                    if (auditStatusTv.getParent() != null && Store.autoReview(this)) {
                        auditStatusTv.setText("已开启：工作模式下敏感操作由 " + Review.resolveModel(this) + " 只读审查");
                    }
                    toast("审核模型：" + Review.resolveModel(this));
                });
            }
            c2.addView(rrow);
            styleReviewChips(rtags, Store.reviewModelPref(this));
        } else {
            c2.addView(desc("当前使用自定义服务商「" + Store.providerName(this) + "」，审核默认用主模型；如需单独指定审核模型，请在服务商设置里填写「审核模型」（留空=同主模型）。"));
            c2.addView(Theme.space(this, 8));
            TextView toProv = Theme.ghostButton(this, "去模型与 API 设置审核模型", Theme.TXT, v -> openPage("model"));
            toProv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            c2.addView(toProv);
        }
        c2.addView(Theme.space(this, 10));
        c2.addView(desc((Store.isOfficialProvider(Store.activeProvider(this))
                ? "「自动互补」：主模型是 deepseek-flash 时用 deepseek-v4-pro 审查，主模型是 deepseek-v4-pro 时用 deepseek-flash 审查；"
                : "当前为自定义服务商：默认使用该服务商的主模型（或服务商设置里的审核模型）审查；") + "单次审查约 300–600 tokens。\n"
                + "规则（参考 DeepSeek Harness 社区 dsh-auto-review / dsh-perm-gate 模式）：\n"
                + "1. 确定性硬禁止先于模型与人工确认：明文 HTTP 外发凭据/鉴权头、受保护路径（/system /data /proc 等及公共存储 Android/data|obb|media）、空号码/空路径、越界删除路径直接拒绝，不调用模型、永不被覆盖。\n"
                + "2. 第二模型只读：只返回 allow / deny + 风险等级 + 理由，不拥有任何工具，不扩大权限。\n"
                + "3. 失败关闭：超时（连接 8s / 读取 20s）、网络错误、返回格式异常，一律按拒绝处理。\n"
                + "4. 预算与熔断：每个任务最多 10 次审查；连续 3 次拒绝或近 10 次 6 次拒绝后熔断，后续敏感操作转人工确认。\n"
                + "5. 拒绝理由回注主模型（[自动审核-拒绝] / [自动审核-失败关闭] / [自动审核-硬禁止]），避免主模型盲目重试。\n"
                + "6. 参数与用户上下文先脱敏（api_key / token / password / sk-… / JWT / 私钥形状）；全部裁决写入审核台账与审计日志。"));
        c2.addView(Theme.space(this, 8));
        TextView toReviews = Theme.ghostButton(this, "查看审核记录", Theme.TXT, v -> openPage("reviews"));
        toReviews.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c2.addView(toReviews);
        addCard(b, c2);

        // ---- 工具清单 ----
        LinearLayout c3 = cardView();
        c3.addView(label("工具清单", Theme.TXT_DIM));
        String[] names = {"get_time", "get_battery", "get_device_info", "weather", "open_app", "dial", "sms_draft", "flashlight",
                "set_volume", "media_control", "alarm_set", "sms_send", "call_direct", "file_delete",
                "ui_observe", "ui_action", "http_request", "file_read", "file_write", "open_settings",
                "root_status", "cpu_info", "cpu_set", "cpu_restore", "cpu_restore_all", "mem_drop"};
        String[] cn = {"查时间", "查电量", "设备信息", "查天气", "打开应用", "打开拨号盘", "短信草稿", "手电筒",
                "设置音量", "媒体控制", "设闹钟", "直接发短信", "直接拨号", "删除文件",
                "屏幕观察（无障碍）", "屏幕操作（无障碍）", "HTTP 请求 / 读网页", "读取公共存储文件", "写入 / 移动 / 删除文件", "打开系统设置面板",
                "Root 状态", "CPU 信息", "CPU 调频", "恢复指定改动", "恢复全部改动", "清系统缓存"};
        for (int i = 0; i < names.length; i++) {
            int tier = Tools.tierOf(this, names[i]);
            String lname = Tools.levelName(tier);
            int lcolor = Theme.tierColor(tier);
            LinearLayout row = Theme.row(this);
            row.setPadding(0, Theme.dpi(this, 6), 0, Theme.dpi(this, 6));
            TextView tag = Theme.tvBold(this, lname, 10.5f, lcolor);
            tag.setGravity(Gravity.CENTER);
            tag.setPadding(Theme.dpi(this, 5), Theme.dpi(this, 2), Theme.dpi(this, 5), Theme.dpi(this, 2));
            tag.setBackground(Theme.roundStroke(Theme.alpha(lcolor, 0.10f), Theme.alpha(lcolor, 0.28f), Theme.dpi(this, 1), Theme.dp(this, 5)));
            tag.setLayoutParams(new LinearLayout.LayoutParams(Theme.dpi(this, 44), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(tag);
            row.addView(Theme.hspace(this, 8));
            row.addView(Theme.tv(this, cn[i], 13, Theme.TXT));
            TextView en = Theme.mono(this, names[i], 10.5f, Theme.TXT_FAINT);
            en.setGravity(Gravity.END);
            row.addView(en, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            c3.addView(row);
        }
        c3.addView(Theme.space(this, 6));
        c3.addView(desc("通用原语：ui_observe / ui_action 通过无障碍操作任意 App（观察元素 → 点击 / 长按 / 输入 / 滚动 / 返回等，支持批量 steps），不需要为一个 App 预先造工具；http_request 访问任意公开 HTTP API / 网页；file_read / file_write 管理公共存储；open_settings 打开系统设置面板。\n"
                + "动态档位：ui_action 的 click/tap/input/clear_text/long_press/swipe 等界面写操作、ui_macro 屏幕宏、非只读（POST/PUT/PATCH/DELETE）或带鉴权头/请求体的 http_request 均按敏感档（T2）审批；只读 GET、back/home/recents/scroll/wait 属基础档。聊天模式仅能用基础档。\n"
                + "自造工具（tool_create）只用于把固定复用流程保存为 open_url / web_get / http_request / ui_macro / root_op，一次性任务直接用通用原语。\n"
                + "硬禁止（程序写死，任何档位都拒绝）：改系统分区、删系统文件、刷机 / 写分区、改 SELinux、清数据、卸载系统应用；明文 HTTP 外发凭据/鉴权头、受保护路径、空号码/空路径、越界删除路径直接拒绝。Root 能力包只接受白名单 typed ops，没有任意 shell。"));
        addCard(b, c3);

        // ---- 审计日志 ----
        LinearLayout c5 = cardView();
        c5.addView(label("审计日志", Theme.TXT_DIM));
        c5.addView(Theme.space(this, 4));
        List<JSONObject> logs = Store.auditList(this, 40);
        if (logs.isEmpty()) c5.addView(desc("暂无记录"));
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
        for (JSONObject o : logs) {
            String cat = o.optString("cat");
            String line = f.format(new Date(o.optLong("t"))) + "  [" + cat + "] " + o.optString("d");
            int col = "deny".equals(cat) ? Theme.T2 : ("root".equals(cat) ? Theme.T3 : ("review".equals(cat) ? Theme.ACCENT2 : Theme.TXT_DIM));
            TextView t = Theme.mono(this, line, 10.5f, col);
            t.setPadding(0, Theme.dpi(this, 3), 0, Theme.dpi(this, 3));
            c5.addView(t);
        }
        c5.addView(Theme.space(this, 8));
        TextView exp = Theme.ghostButton(this, "导出脱敏日志到剪贴板", Theme.TXT, v -> {
            String all = Store.auditExport(this);
            all = all.replaceAll("sk-[A-Za-z0-9]{8,}", "sk-***");
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("486-audit", all));
            toast("已复制 " + all.length() + " 字到剪贴板");
        });
        exp.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c5.addView(exp);
        addCard(b, c5);

        // ---- 系统权限 ----
        LinearLayout c6 = cardView();
        c6.addView(label("系统权限", Theme.TXT_DIM));
        String[][] perms = {
                {Manifest.permission.RECORD_AUDIO, "麦克风（唤醒 / 语音识别）"},
                {Manifest.permission.POST_NOTIFICATIONS, "通知（唤醒前台服务）"},
                {Manifest.permission.CAMERA, "相机（手电筒）"},
                {Manifest.permission.SEND_SMS, "发送短信（敏感）"},
                {Manifest.permission.CALL_PHONE, "直接拨号（敏感）"},
        };
        for (String[] pm : perms) {
            boolean g = checkSelfPermission(pm[0]) == PackageManager.PERMISSION_GRANTED;
            LinearLayout row = Theme.row(this);
            row.setPadding(0, Theme.dpi(this, 6), 0, Theme.dpi(this, 6));
            row.addView(Theme.tv(this, pm[1], 13, Theme.TXT), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (g) row.addView(Theme.tag(this, "已授予", Theme.T0));
            else {
                TextView btn = Theme.tag(this, "点击授权", Theme.T2);
                btn.setClickable(true);
                btn.setPadding(Theme.dpi(this, 9), Theme.dpi(this, 5), Theme.dpi(this, 9), Theme.dpi(this, 5));
                btn.setOnClickListener(v -> requestPermissions(new String[]{pm[0]}, 100 + pm[0].hashCode() % 50));
                row.addView(btn);
            }
            c6.addView(row);
        }
        {
            boolean ov = Overlay.hasOverlayPermission(this);
            LinearLayout row = Theme.row(this);
            row.setPadding(0, Theme.dpi(this, 6), 0, Theme.dpi(this, 6));
            row.addView(Theme.tv(this, "悬浮窗（工作模式悬浮球 / 唤醒面板）", 13, Theme.TXT), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (ov) row.addView(Theme.tag(this, "已授予", Theme.T0));
            else {
                TextView btn = Theme.tag(this, "去授权", Theme.T2);
                btn.setClickable(true);
                btn.setPadding(Theme.dpi(this, 9), Theme.dpi(this, 5), Theme.dpi(this, 9), Theme.dpi(this, 5));
                btn.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
                row.addView(btn);
            }
            c6.addView(row);
        }
        {
            boolean acc = UiAccessService.ready();
            LinearLayout row = Theme.row(this);
            row.setPadding(0, Theme.dpi(this, 6), 0, Theme.dpi(this, 6));
            row.addView(Theme.tv(this, "屏幕操作（无障碍：ui_observe / ui_action）", 13, Theme.TXT), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (acc) row.addView(Theme.tag(this, "已开启", Theme.T0));
            else {
                TextView btn = Theme.tag(this, "去开启", Theme.T2);
                btn.setClickable(true);
                btn.setPadding(Theme.dpi(this, 9), Theme.dpi(this, 5), Theme.dpi(this, 9), Theme.dpi(this, 5));
                btn.setOnClickListener(v -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        toast("请在无障碍列表选择「已下载的服务」→「486 屏幕操作」开启");
                    } catch (Throwable t) { toast("无法打开无障碍设置"); }
                });
                row.addView(btn);
            }
            c6.addView(row);
        }
        {
            boolean files = Environment.isExternalStorageManager();
            LinearLayout row = Theme.row(this);
            row.setPadding(0, Theme.dpi(this, 6), 0, Theme.dpi(this, 6));
            row.addView(Theme.tv(this, "所有文件访问（file_read / file_write）", 13, Theme.TXT), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (files) row.addView(Theme.tag(this, "已授予", Theme.T0));
            else {
                TextView btn = Theme.tag(this, "去授权", Theme.T2);
                btn.setClickable(true);
                btn.setPadding(Theme.dpi(this, 9), Theme.dpi(this, 5), Theme.dpi(this, 9), Theme.dpi(this, 5));
                btn.setOnClickListener(v -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
                    } catch (Throwable t) {
                        try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); } catch (Throwable t2) { toast("无法打开所有文件访问设置"); }
                    }
                });
                row.addView(btn);
            }
            c6.addView(row);
        }
        addCard(b, c6);
        return p;
    }

    private void styleReviewChips(TextView[] tags, String sel) {
        String[] rv = {"auto", Store.MODEL_FLASH, Store.MODEL_PRO};
        for (int i = 0; i < tags.length; i++) {
            boolean on = rv[i].equals(sel);
            tags[i].setTextColor(on ? Theme.ACCENT : Theme.TXT_DIM);
            tags[i].setBackground(Theme.roundStroke(on ? Theme.alpha(Theme.ACCENT, 0.12f) : Theme.SURFACE2,
                    on ? Theme.alpha(Theme.ACCENT, 0.42f) : Theme.BORDER, Theme.dpi(this, 1), Theme.dp(this, 8)));
        }
    }

    private void backToHome() {
        while (!pageStack.isEmpty()) {
            View v = pageStack.remove(pageStack.size() - 1);
            if (v != null && v.getParent() == host) host.removeView(v);
        }
        pageKeys.clear();
        currentPage = "";
        syncPageAccessibility();
        updateModeTabs();
        if (!busy) renderMsgs();
    }

    private void rebuildChanges(LinearLayout c3) {
        while (c3.getChildCount() > 1) c3.removeViewAt(c3.getChildCount() - 1);
        JSONArray arr = Store.changes(this);
        if (arr.length() == 0) {
            c3.addView(desc("暂无待恢复的改动。Root 工具改动 CPU 等参数后会自动记录在这里。"));
            return;
        }
        c3.addView(desc("共 " + arr.length() + " 项待恢复。恢复只还原记录里的原值，任何权限档位下都可执行。"));
        c3.addView(Theme.space(this, 4));
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            final String id = o.optString("id");
            LinearLayout box = Theme.col(this);
            box.setBackground(Theme.roundStroke(Theme.alpha(Theme.DANGER, 0.06f), Theme.alpha(Theme.DANGER, 0.28f), Theme.dpi(this, 1), Theme.dp(this, 10)));
            box.setPadding(Theme.dpi(this, 12), Theme.dpi(this, 10), Theme.dpi(this, 12), Theme.dpi(this, 10));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = Theme.dpi(this, 8);
            box.addView(Theme.tvBold(this, "#" + id + "  " + o.optString("title") + "  ·  " + f.format(new Date(o.optLong("t"))), 12.5f, Theme.DANGER));
            TextView d = Theme.tv(this, o.optString("explain"), 11.5f, Theme.TXT_DIM);
            d.setLineSpacing(Theme.dp(this, 2), 1f);
            box.addView(d);
            box.addView(Theme.space(this, 6));
            TextView restore = Theme.ghostButton(this, "恢复这一项到原值", Theme.TXT, v -> {
                JSONObject q = new JSONObject();
                try { q.put("record_id", id); } catch (Exception ignored) {}
                toast("正在恢复 #" + id + "…");
                new Thread(() -> {
                    Tools.Out out = Tools.exec(MainActivity.this, "cpu_restore", q);
                    Store.audit(MainActivity.this, "root", "恢复 #" + id + "：" + Theme.ellipsize(out.text, 120));
                    final String text = out.text;
                    ui.post(() -> {
                        toast(text);
                        rebuildChanges(c3);
                    });
                }, "restore-one").start();
            });
            box.addView(restore);
            c3.addView(box, bp);
        }
        c3.addView(Theme.space(this, 8));
        TextView all = Theme.button(this, "一键恢复全部（" + arr.length() + " 项）", Theme.DANGER, v -> confirmRestoreAll(() -> rebuildChanges(c3)));
        all.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c3.addView(all);
    }

    // ---------------- 记忆 ----------------
    private View pageMemory() {
        LinearLayout p = basePage("长期记忆", "仅聊天模式使用，与工作会话完全隔离");
        LinearLayout b = body(p);
        rebuildMemory(b);
        return p;
    }

    private void rebuildMemory(LinearLayout b) {
        b.removeAllViews();
        LinearLayout add = cardView();
        add.addView(label("添加一条记忆", Theme.TXT_DIM));
        add.addView(Theme.space(this, 6));
        pageInput = field("例如：我喜欢简洁的回答", "", false);
        add.addView(pageInput);
        add.addView(Theme.space(this, 8));
        TextView addBtn = Theme.button(this, "记住", Theme.ACCENT, v -> {
            String s = pageInput.getText() == null ? "" : pageInput.getText().toString().trim();
            if (s.isEmpty()) return;
            Store.addMemory(this, s);
            Store.audit(this, "sys", "添加记忆：" + Theme.ellipsize(s, 40));
            rebuildMemory(b);
        });
        addBtn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        add.addView(addBtn);
        b.addView(add);

        List<String> mem = Store.memory(this);
        LinearLayout c = cardView();
        c.addView(label("已记住 " + mem.size() + " 条", Theme.TXT_DIM));
        if (mem.isEmpty()) c.addView(desc("还没有记忆。聊天时直接说「记住…」或在这里添加。"));
        for (int i = 0; i < mem.size(); i++) {
            final int idx = i;
            LinearLayout row = Theme.row(this);
            row.setPadding(0, Theme.dpi(this, 9), 0, Theme.dpi(this, 9));
            TextView num = Theme.mono(this, String.format(Locale.CHINA, "%02d", i + 1), 11, Theme.TXT_FAINT);
            row.addView(num);
            View sp = new View(this); sp.setLayoutParams(new LinearLayout.LayoutParams(Theme.dpi(this, 10), 1)); row.addView(sp);
            TextView t = Theme.tv(this, mem.get(i), 13.5f, Theme.TXT);
            t.setLineSpacing(Theme.dp(this, 2), 1f);
            row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView del = Theme.textButton(this, "删除", Theme.DANGER, v -> {
                Store.removeMemory(this, idx);
                rebuildMemory(b);
            });
            row.addView(del);
            c.addView(row);
            if (i < mem.size() - 1) c.addView(Theme.divider(this));
        }
        if (!mem.isEmpty()) {
            c.addView(Theme.space(this, 6));
            TextView clear = Theme.ghostButton(this, "清空全部记忆", Theme.DANGER, v -> {
                AlertDialog ad = new AlertDialog.Builder(this, Theme.dialogTheme()).setTitle("清空全部长期记忆？").setMessage("删除后聊天里的 486 将不再记得这些事。")
                        .setPositiveButton("清空", (d, w) -> { Store.clearMemory(this); Store.audit(this, "sys", "清空长期记忆"); rebuildMemory(b); })
                        .setNegativeButton("取消", null).create();
                ad.show();
                tintDialog(ad);
            });
            clear.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            c.addView(clear);
        }
        b.addView(c);
    }

    // ---------------- 我的工具 ----------------
    private View pageMyTools() {
        LinearLayout p = basePage("我的工具", "486 自造的单功能工具，收录前均经你确认");
        LinearLayout b = body(p);
        rebuildMyTools(b);
        return p;
    }

    private void rebuildMyTools(LinearLayout b) {
        b.removeAllViews();
        JSONArray arr = Store.myTools(this);
        if (arr.length() == 0) {
            LinearLayout c = cardView();
            c.addView(desc("还没有自造工具。\n一次性任务直接用通用原语（ui_observe / ui_action 操作任意 App、http_request 访问接口、file_read / file_write 处理文件），不需要提前造工具。\n\n只有可复用的固定流程才需要造工具：在聊天或工作模式里直接说，例如「把打开哔哩哔哩搜索并输入关键词保存成工具」，486 会先说明要造什么，你确认一次后收录到这里。\n\n支持五类动作：open_url（打开网址）、web_get（读网页文本）、http_request（固定方法/请求头/请求体模板的 HTTP 请求）、ui_macro（固定屏幕操作步骤宏）、root_op（固定一个 Root 能力包操作，Root 档）。"));
            b.addView(c);
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject t = arr.optJSONObject(i);
            if (t == null) continue;
            final String name = t.optString("name");
            int tier = Tools.normalizedMyTier(t);
            String action = t.optString("action", "");
            LinearLayout c = cardView();
            LinearLayout head = Theme.row(this);
            head.addView(Theme.mono(this, name, 14, Theme.TXT), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(Theme.tag(this, Tools.levelName(tier), Theme.tierColor(tier)));
            c.addView(head);
            TextView d = Theme.tv(this, t.optString("desc"), 12, Theme.TXT_DIM);
            d.setPadding(0, Theme.dpi(this, 6), 0, 0);
            c.addView(d);
            String detail;
            if ("open_url".equals(action) || "web_get".equals(action)) {
                detail = "模板：" + t.optString("template");
            } else if ("http_request".equals(action)) {
                String hs = t.optString("headers", "");
                String bodyTpl = t.optString("body_template", "");
                detail = "方法：" + t.optString("method", "GET")
                        + "\n模板：" + t.optString("template")
                        + (hs.isEmpty() ? "" : "\n请求头：" + Theme.ellipsize(Review.redact(hs), 160))
                        + (bodyTpl.isEmpty() ? "" : "\n请求体模板：" + Theme.ellipsize(Review.redact(bodyTpl), 120));
            } else if ("ui_macro".equals(action)) {
                detail = "屏幕步骤：" + Theme.ellipsize(t.optString("steps", ""), 240);
            } else if ("root_op".equals(action)) {
                detail = "Root 操作：" + t.optString("root_op") + " " + t.optString("root_params");
            } else {
                detail = "未知动作：" + action;
            }
            TextView dd = Theme.mono(this, detail, 10.5f, Theme.TXT_FAINT);
            dd.setPadding(0, Theme.dpi(this, 6), 0, Theme.dpi(this, 8));
            c.addView(dd);
            TextView del = Theme.ghostButton(this, "删除这个工具", Theme.DANGER, v -> {
                Store.removeMyTool(this, name);
                Store.audit(this, "sys", "删除自造工具 " + name);
                rebuildMyTools(b);
            });
            del.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            c.addView(del);
            b.addView(c);
        }
    }

    // ---------------- 高级与维护 ----------------
    private View pageMaint() {
        LinearLayout p = basePage("高级与维护", "电源键接管 · 服务自诊 · 调试");
        LinearLayout b = body(p);
        LinearLayout c = cardView();
        c.addView(label("电源键接管（需要临时 Root）", Theme.TXT_DIM));
        c.addView(Theme.space(this, 4));
        JSONObject gs = Store.guardState(this);
        final TextView statusTv = Theme.tv(this, gs == null ? "尚未刷新" : gs.optString("msg"), 12.5f, Theme.TXT_DIM);
        statusTv.setLineSpacing(Theme.dp(this, 2), 1f);
        c.addView(statusTv);
        c.addView(Theme.space(this, 10));
        LinearLayout r = Theme.row(this);
        TextView refresh = Theme.ghostButton(this, "刷新状态", Theme.TXT, v -> {
            if (statusTv.getParent() == null) return;
            statusTv.setText("正在检测 Root 与接管状态…");
            new Thread(() -> {
                Root.refresh(this);
                ui.post(() -> {
                    if (statusTv.getParent() == null) return;
                    JSONObject g = Store.guardState(this);
                    statusTv.setText(g == null ? "未知" : g.optString("msg"));
                    updateStatus();
                });
            }, "maint-refresh").start();
        });
        refresh.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(refresh);
        View g1 = new View(this); g1.setLayoutParams(new LinearLayout.LayoutParams(Theme.dpi(this, 8), 1)); r.addView(g1);
        TextView on = Theme.button(this, "开启接管", Theme.T2, v -> {
            if (statusTv.getParent() == null) return;
            statusTv.setText("正在开启接管（禁用 Halo 入口 + 启动电源键监听）…");
            Store.prefs(this).edit().putBoolean("tk_wanted", true).apply();
            new Thread(() -> {
                String msg = Root.takeoverOn(this);
                Root.refresh(this);
                ui.post(() -> {
                    if (statusTv.getParent() != null) statusTv.setText(msg);
                    toast(msg);
                    updateStatus();
                });
            }, "takeover-on").start();
        });
        on.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(on);
        c.addView(r);
        c.addView(Theme.space(this, 8));
        TextView off = Theme.ghostButton(this, "切回原生语音助手", Theme.TXT_DIM, v -> {
            AlertDialog ad = new AlertDialog.Builder(this, Theme.dialogTheme()).setTitle("切回原生语音助手？")
                    .setMessage("将恢复 Halo 入口并停止电源键接管。486 的语音唤醒、聊天、语音识别仍可正常使用。")
                    .setPositiveButton("切回原生", (d, w) -> {
                        Store.prefs(this).edit().putBoolean("tk_wanted", false).apply();
                        if (statusTv.getParent() != null) statusTv.setText("正在切回原生…");
                        new Thread(() -> {
                            String msg = Root.takeoverOff(this);
                            Root.refresh(this);
                            ui.post(() -> {
                                if (statusTv.getParent() != null) statusTv.setText(msg);
                                toast(msg);
                                updateStatus();
                            });
                        }, "takeover-off").start();
                    }).setNegativeButton("取消", null).create();
            ad.show();
            tintDialog(ad);
        });
        off.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c.addView(off);
        c.addView(Theme.space(this, 10));
        c.addView(desc("接管只影响原生 Halo 的入口：禁用它的电源长按 / 语音广播接收器，并把电源键长按交给 486。重启后临时 Root 会丢，届时 486 仍能语音唤醒、聊天、使用非 Root 工具；在 PC 上重新激活 Root 后点一次「开启接管」即可恢复。"));
        addCard(b, c);

        LinearLayout c2 = cardView();
        c2.addView(label("语音唤醒服务", Theme.TXT_DIM));
        c2.addView(Theme.space(this, 4));
        TextView kst = Theme.mono(this, kwsStatusText(), 11, Theme.TXT_DIM);
        kst.setLineSpacing(Theme.dp(this, 2.5f), 1f);
        c2.addView(kst);
        c2.addView(Theme.space(this, 10));
        LinearLayout r2 = Theme.row(this);
        TextView krestart = Theme.button(this, "重启唤醒服务", Theme.ACCENT, v -> {
            if (kst.getParent() == null) return;
            WakeKwsService.stop(this);
            kst.setText("重启中…");
            ui.postDelayed(() -> {
                if (kst.getParent() == null) return;
                startKwsIfNeeded();
                ui.postDelayed(() -> { if (kst.getParent() != null) kst.setText(kwsStatusText()); }, 1500);
            }, 400);
        });
        krestart.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r2.addView(krestart);
        View g3 = new View(this); g3.setLayoutParams(new LinearLayout.LayoutParams(Theme.dpi(this, 8), 1)); r2.addView(g3);
        TextView sim = Theme.ghostButton(this, "模拟唤醒", Theme.TXT, v -> {
            try { startActivity(new Intent(this, WakeActivity.class).putExtra("src", "voice")); } catch (Throwable ignored) {}
        });
        sim.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r2.addView(sim);
        c2.addView(r2);
        addCard(b, c2);

        LinearLayout c3 = cardView();
        c3.addView(label("调试输入", Theme.TXT_DIM));
        c3.addView(Theme.space(this, 4));
        c3.addView(desc("向语音面板注入一句文字，走完整对话链路（消耗少量额度）。"));
        c3.addView(Theme.space(this, 8));
        final EditText dbgInput = field("例如：现在几点", "", false);
        c3.addView(dbgInput);
        c3.addView(Theme.space(this, 8));
        TextView dbg = Theme.ghostButton(this, "用语音面板发送这句话", Theme.TXT, v -> {
            String t = dbgInput.getText() == null ? "" : dbgInput.getText().toString().trim();
            if (t.isEmpty()) return;
            try {
                startActivity(new Intent(this, WakeActivity.class).putExtra("src", "test").putExtra("q", t));
            } catch (Throwable ignored) {
            }
        });
        dbg.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c3.addView(dbg);
        addCard(b, c3);
        return p;
    }

    // ---------------- 关于 ----------------
    private View pageAbout() {
        LinearLayout p = basePage("关于 486", "v1.0 · 稳定性修复 + 通用执行原语 + 自定义服务商 + 多模态 + 官方联网");
        LinearLayout b = body(p);
        LinearLayout c = cardView();
        c.addView(label("能力", Theme.TXT_DIM));
        c.addView(Theme.space(this, 4));
        c.addView(desc("语音唤醒：说「" + Kws.WAKE_WORD + "」或长按电源键（接管后），弹出半悬浮语音面板；点面板右下角按钮可立即发送或打断，点「全屏」带过渡动效进入 486 全屏会话（后台生成不中断）\n"
                + "应用内语音：主页左下角麦克风直接进入全屏语音对话，返回自动收成半窗浮卡\n"
                + "聊天模式：日常对话、长期记忆、上下文自动压缩、恢复/复制/重新生成；长按任意消息可复制、重新生成回答；生成中右下角按钮切换为停止\n"
                + "工作模式：基础 / 敏感 / Root 三档权限，主页一点即切；敏感操作可人工确认或由第二模型自动审核（失败关闭、预算熔断、参数脱敏、台账审计）；Root 档（CPU 调频 / 清缓存，每步说明，改动可恢复）\n"
                + "任务运行中屏幕右侧常驻两个悬浮球：进度球 + 按住 0.5 秒强停球，结束后自动消失\n"
                + "通用执行原语：ui_observe / ui_action（无障碍观察屏幕元素并点击、长按、输入、滚动、返回，可批量 steps，支持任意 App）；http_request（任意公开 HTTP API / 网页）；file_read / file_write（公共存储读写、搜索、移动、删除）；open_settings（系统设置面板）\n"
                + "预置快捷工具：打开应用、列出应用、短信/拨号、手电筒、音量、媒体控制、闹钟、计时器、相机、网页搜索、打开网址、地图搜索\n"
                + "模型服务商：DeepSeek 官方（deepseek-flash / deepseek-v4-pro）与自定义 OpenAI 兼容服务商（Base URL、Key、模型名、审核模型、额外请求头），可切换、编辑、删除、GET /models 零 token 测试连接\n"
                + "自造工具：把固定复用流程保存为 open_url / web_get / http_request / ui_macro / root_op，确认收录后进入「我的工具」\n"
                + "外观：工具感单色界面、无表情符号，跟随系统亮暗模式自动切换\n"
                + "审计日志可在权限页查看并导出脱敏文本，文件过大时自动按行裁剪轮转（约 512KB，不是只增不减）；自动审核裁决另有台账（最近 80 条）"));
        c.addView(Theme.space(this, 12));
        TextView guide = Theme.ghostButton(this, "重新查看首次引导", Theme.TXT, v -> {
            guideShown = false;
            showGuide();
        });
        guide.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c.addView(guide);
        addCard(b, c);
        LinearLayout c2 = cardView();
        c2.addView(label("安全边界", Theme.TXT_DIM));
        c2.addView(Theme.space(this, 4));
        c2.addView(desc("原生 Halo 可随时切回，486 不会偷偷接管系统\n"
                + "Root 丢失（重启）后，语音唤醒 / 语音识别 / 聊天 / 非 Root 工具照常可用，Root 档自动不可用\n"
                + "自动审核只是审批建议：第二模型不拥有工具、不扩大权限；确定性硬禁止先于模型，失败一律关闭\n"
                + "硬禁止：系统分区 / 系统文件 / SELinux / 清数据 / 刷机，任何档位都会拒绝；明文 HTTP 外发凭据/鉴权头、受保护路径、空号码/空路径、越界删除路径同样硬拒绝\n"
                + "API Key 使用本机密钥异或 + Base64 存储，不写入日志和界面；审核与工具参数摘要统一脱敏，自定义服务商支持清除已保存 Key 和使用无 Key 本地服务\n"
                + "无障碍屏幕操作需用户手动开启，可随时关闭；仅当 486 调用 ui_observe / ui_action 时读取当前窗口；所有文件访问权限同样可随时关闭"));
        addCard(b, c2);
        return p;
    }

    // ---------------- 首次引导 ----------------
    private void showGuide() {
        if (guideShown || isFinishing()) return;
        guideShown = true;
        String[] titles = {"486", "语音", "权限"};
        String[] pages = {
                "住在手机里的语音助手。\n\n"
                        + "· 说出「" + Kws.WAKE_WORD + "」或长按电源键（接管后）唤醒\n"
                        + "· 顶部分段切换「聊天 / 工作」两种模式；下方权限条一点即切 基础 / 敏感 / Root"
                        + "\n· 空会话有常用指令可一键发送；左下角麦克风进入全屏语音对话；生成中右下角为停止按钮"
                        + "\n· 右上角进入会话记录与设置；唤醒监听纯本地，不需要 Root"
                        + "\n· 界面跟随系统亮暗模式自动切换",
                "· 唤醒后：轻震动 + 提示音（媒体静音时无声），弹出半悬浮语音面板，可下拉关闭，不打断前台应用\n"
                        + "· 边说边显示文字，停顿自动发送；也可点右侧按钮立即发送或停止打断；回答后 5 秒内可继续追问，8 秒无语音自动退出\n"
                        + "· 极简 TTS：回答完成后自动朗读要点（最多 180 字，完整 Markdown 排版看面板/应用）；点「全屏」打开 486 工作应用，生成中的回答继续在后台完成\n"
                        + "· 不想唤醒时可在这里关闭唤醒监听",
                "· 三档权限：基础（原只读+普通合并，直接执行）/ 敏感（短信、直接拨号、写文件、界面点击/输入/滑动、ui_macro、非只读/带鉴权的 HTTP 请求，需审批）/ Root（CPU 调频、清缓存）\n"
                        + "· 聊天模式只用基础；点敏感或 Root 会自动切到工作模式，切回聊天自动降回基础\n"
                        + "· 敏感审批可选「人工」或「自动审核」：自动审核由第二模型只读裁决，硬禁止先于模型、失败关闭、预算熔断\n"
                        + "· 人设、模型、语音、审核记录、记忆、工具都在「设置」里"
        };
        AlertDialog.Builder b = new AlertDialog.Builder(this, Theme.dialogTheme())
                .setTitle(titles[0])
                .setMessage(pages[0])
                .setPositiveButton("下一步", null)
                .setNegativeButton("跳过", (d, w) -> Store.prefs(this).edit().putBoolean("guide_done", true).apply());
        final AlertDialog[] dlg = new AlertDialog[1];
        dlg[0] = b.create();
        dlg[0].show();
        tintDialog(dlg[0]);
        dlg[0].getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Object tag = v.getTag();
            int next = 1;
            if (tag instanceof Integer) next = (Integer) tag;
            if (next < pages.length) {
                dlg[0].setTitle(titles[next]);
                dlg[0].setMessage(pages[next]);
                v.setTag(next + 1);
                if (next == pages.length - 1) ((TextView) v).setText("开始使用");
            } else {
                Store.prefs(this).edit().putBoolean("guide_done", true).apply();
                dlg[0].dismiss();
            }
        });
    }

    // ---------------- 权限 / KWS / 生命周期 ----------------
    private void askPermissions() {
        java.util.ArrayList<String> need = new java.util.ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO);
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 486);
    }

    private void startKwsIfNeeded() {
        if (!Store.kwsOn(this)) {
            WakeKwsService.stop(this);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        if (Kws.modelDir(this) == null) {
            Kws.lastState = "缺少 KWS 模型";
            return;
        }
        WakeKwsService.start(this);
    }

    private void onResumeRefresh() {
        new Thread(() -> {
            try { Root.refresh(getApplicationContext()); } catch (Throwable ignored) {}
            ui.post(this::updateStatus);
        }, "guard-refresh").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从悬浮窗/系统权限设置返回：仅当权限确实已授予才执行挂起的工作模式切换
        if (pendingWorkLevel >= 0 || pendingWorkMode) {
            boolean granted = Overlay.hasOverlayPermission(this);
            if (granted) {
                if (pendingWorkLevel >= 0) {
                    int lvl = pendingWorkLevel;
                    pendingWorkLevel = -1;
                    pendingWorkMode = false;
                    if (!busy) enterWorkWithPerm(lvl);
                } else {
                    pendingWorkMode = false;
                    if (!busy && !"work".equals(mode)) applySwitchMode("work");
                }
            } else {
                pendingWorkLevel = -1;
                pendingWorkMode = false;
                toast("未授予悬浮窗权限，保持在当前模式");
            }
        }
        if (currentPage.isEmpty()) updateModeTabs();
        else if ("perm".equals(currentPage) || "settings".equals(currentPage)) rebuildTopPage();
        if (Store.kwsOn(this) && WakeKwsService.alive) Kws.paused = false;
        // 配置变化/旋转重建 Activity 后，原后台任务仍在跑：恢复自动刷新轮询
        if (!busy && sessionId != null && !sessionId.isEmpty() && Chat.isActive(sessionId)) {
            handoffSession = sessionId;
            handoffCount = -1;
            ui.removeCallbacks(handoffPoll);
            ui.postDelayed(handoffPoll, 350);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 486) startKwsIfNeeded();
        if ("perm".equals(currentPage)) rebuildTopPage();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(handoffPoll);
        cancelPendingConfirm();
        // 配置变化/旋转会重建 Activity 但任务应继续；只有真正销毁时才取消后台任务
        if (busy && task != null && !isChangingConfigurations()) {
            try { task.cancel(); } catch (Throwable ignored) {}
        }
        try { Overlay.get(this).hide(); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    private void tintDialog(AlertDialog d) {
        Theme.styleDialog(d, this);
    }

    private void toast(String s) {
        try { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) {}
    }
}