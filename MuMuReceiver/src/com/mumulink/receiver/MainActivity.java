package com.mumulink.receiver;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * MuMuLink 接收端主界面（安卓-安卓接收端）。
 * 界面模仿 PC 端连接引导：宽屏时左侧是教程（上方插画、下方说明 + 手动/自动翻页），
 * 右侧是连接操作（自动刷新的设备列表 + 4 段式地址输入 + 设置 / 连接），一屏显示不滚动。
 * 播放时全屏显示 GL 画面 + 仿 PC 端自绘 HUD；返回键弹出快捷设置（拉伸 / 插帧 / FSR / HUD），
 * 快捷设置里的「断开投送」回到引导页。
 * TV 端只做一件事：直连掌机（本机直接连掌机无线调试），不再提供电脑投送。
 */
public final class MainActivity extends Activity implements Player.Listener, Player.DirectEnv,
        GlVideoView.SurfaceCallback, SettingsPage.Listener {

    private static final String D_HOST = "direct_host";
    private static final String D_PORT = "direct_port";
    private static final String D_AUTO = "direct_auto";

    /** 引导步骤。 */
    private static final class Step {
        final int art;
        final boolean deviceSide;
        final String pill;
        final String title;
        final String body;
        final String tip;

        Step(int art, boolean deviceSide, String pill, String title, String body, String tip) {
            this.art = art;
            this.deviceSide = deviceSide;
            this.pill = pill;
            this.title = title;
            this.body = body;
            this.tip = tip;
        }
    }

    private static final Step[] DIRECT_STEPS = {
            new Step(GuideArtView.K_USB, true, "电脑端", "先用电脑帮掌机开一次无线调试",
                    "拿一根能传数据的数据线，把掌机插到电脑上。电脑打开 MuMuLink → 连接 → 连接安卓 TV，在弹窗下面点「用数据线开通无线调试」，"
                            + "成功后拔掉数据线：掌机会一直开着无线调试，直到掌机重启。",
                    "没有电脑？在掌机上打开 设置 → 开发者选项 → 无线调试 / 无线 ADB 开关（各品牌名字不一样）。"),
            new Step(GuideArtView.K_WIFI, true, "掌机端", "两台设备连同一个 Wi-Fi",
                    "掌机和这台设备要连同一个路由器（掌机连 5G Wi-Fi 更稳）。电脑开通完会显示掌机地址，一般是 192.168.0.x 这样。",
                    "路由器里别开「访客网络 / AP 隔离」，掌机也别开 VPN，否则两台设备互相找不到。"),
            new Step(GuideArtView.K_PICK, false, "本机", "在下面的列表里点一下掌机",
                    "列表每 4 秒自动刷新，出现 192.168.0.x 就是掌机：点一下选中，再点右下角「连接」。一直没出现？"
                            + "把电脑上显示的掌机地址填到右下角的地址格里，再点「连接」。",
                    "掌机重启后无线调试会关掉，重新用电脑开通一次就行。"),
            new Step(GuideArtView.K_ALLOW, true, "掌机端", "第一次连接要在掌机上点「允许」",
                    "掌机会弹出「允许 USB 调试吗？」：先勾上「一律允许使用这台计算机」，再点「允许」。以后自动记住，不用再点。",
                    "没弹窗？看看掌机是不是锁屏了；或到 开发者选项 → 撤销 USB 调试授权 后重新连一次。"),
            new Step(GuideArtView.K_CONNECTED, false, "本机", "开始游玩",
                    "连上后掌机的画面和声音就出现在这台设备上。点一下屏幕或按遥控器 OK 键可以显示 / 隐藏性能角标；按返回键弹出快捷设置"
                            + "（拉伸方式、插帧、超分 FSR、HUD），里面的「断开投送」重新选设备，「更多设置」里能调清晰度和声音。",
                    "画面卡：把「画面数据量」降到 6~10 Mbps，或最大分辨率改成 720。想更清晰：保持原始分辨率并打开超分（FSR）。"),
    };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SettingsStore store;

    // ---- 界面 ----
    private FrameLayout root;
    private GlVideoView video;
    private HudView hudView;
    private ViewGroup setupPanel;
    private TextView overlay;
    private SettingsPage settingsPage;
    private HelpPage helpPage;      // 使用说明页（正文在 assets/help-zh.txt / help-en.txt）
    private QuickPanel quickPanel;

    private LinearLayout guideBox;
    private GuideArtView guideArt;
    private LinearLayout guideTextCol;
    private LinearLayout guideNav;        // 「上一步 / 下一步」那一行（宽屏时固定在左下角，不跟着滚动）
    private ScrollView guideScroll;       // 宽屏引导区滚动容器（说明文字太长时能滚）
    private LinearLayout guideHost;       // 宽屏滚动容器里的内容盒子（引导块放这里）
    private StepRailView stepRail;
    private TextView guideTitle, guideBody, tipText, guideModeLabel;
    private Button btnPrev, btnNext;
    private boolean guideAuto = true;
    private boolean builtWide;
    private TextView listLabel, ipLabel, scanStatus;
    private RowListView deviceList;
    private Button btnConnect;
    private EditText ip1, ip2, ip3, ip4, portInput;

    // ---- 逻辑 ----
    private Player player;
    private LanScan lanScan;
    private boolean hudVisible = true;
    private int guideStep = 0;
    private long guideStepStart;
    private long guideStepDuration = 6000;
    private String deviceSig = "";
    private int currentState = Player.STATE_STOPPED;
    private String stateDetail;
    private byte[] serverJarCache;
    private final List<String> directHosts = new ArrayList<>();
    private int lastPick = -1;

    // ---- 流信息 / 统计 ----
    private String pcName = "";
    private String lastCodec = "";
    private int lastW, lastH;
    private String lastError;
    private Player.Stats lastStats;

    // ================= 生命周期 =================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        store = new SettingsStore(this);
        lanScan = new LanScan();

        buildUi();
        player = new Player(this, this);
        applySettingsToViews();
        applyImmersive();
        handler.postDelayed(this::autoStart, 350);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (video != null) video.onResume();
        restartGuideTick();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(guideTick);
        if (player != null) player.setSurface(null);
        if (video != null) video.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (lanScan != null) lanScan.stop();
        if (player != null) player.stop();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (isWide() != builtWide) rebuildSetupPanel();
        else rebuildGuideLayout();
        layoutHudCorner();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive();
    }

    private void applyImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void autoStart() {
        // 调试/自动化入口：am start ... --es host 192.168.0.105 --ei port 5555
        Intent it = getIntent();
        String extraHost = it != null ? it.getStringExtra("host") : null;
        if (extraHost != null && !extraHost.isEmpty()) {
            int extraPort = it.getIntExtra("port", Player.DEFAULT_DIRECT_PORT);
            it.removeExtra("host");
            connectTo(extraHost, extraPort);
            return;
        }
        if (store.prefs().getBoolean(D_AUTO, true)) {
            String h = store.prefs().getString(D_HOST, "");
            if (h != null && !h.isEmpty()) {
                connectTo(h, store.prefs().getInt(D_PORT, Player.DEFAULT_DIRECT_PORT));
                return;
            }
        }
        showSetup();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handler.post(this::autoStart);
    }

    // ================= 界面搭建 =================

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackground(UiKit.windowBg());

        video = new GlVideoView(this, this);
        video.setVisibility(View.GONE);
        video.setClickable(true);
        // 不参与系统焦点（否则掌机方向键会退出触摸模式、把焦点给到全屏画面，
        // 系统默认的高亮遮罩就会盖住整个屏幕）；点击显隐 HUD 只需要 clickable。
        video.setFocusable(false);
        video.setOnClickListener(v -> {
            if (currentState == Player.STATE_PLAYING) toggleHud();
        });
        root.addView(video, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        setupPanel = buildSetupPanel();
        root.addView(setupPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        hudView = new HudView(this);
        hudView.setVisibility(View.GONE);
        hudView.setClickable(false);
        root.addView(hudView, new FrameLayout.LayoutParams(
                dp(340), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));

        overlay = new TextView(this);
        overlay.setTextColor(UiKit.TEXT);
        overlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        overlay.setGravity(Gravity.CENTER);
        overlay.setLineSpacing(0, 1.25f);
        overlay.setPadding(dp(24), dp(18), dp(24), dp(18));
        overlay.setBackground(UiKit.roundRect(0xE0000000, dp(14), 0, 0));
        overlay.setVisibility(View.GONE);
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        settingsPage = new SettingsPage(this, store, this);
        settingsPage.setVisibility(View.GONE);
        root.addView(settingsPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        helpPage = new HelpPage(this, () -> closeHelp());
        helpPage.setVisibility(View.GONE);
        root.addView(helpPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        quickPanel = new QuickPanel(this, store, new QuickPanel.Listener() {
            @Override public void onChanged() { applySettingsToViews(); }
            @Override public void onDismissRequested() { hideQuickPanelAnimated(); }
            @Override public void onOpenSettings() { hideQuickPanel(); openSettings(); }
            @Override public void onDisconnect() { hideQuickPanel(); backToSetup(); }
        });
        quickPanel.setVisibility(View.GONE);
        root.addView(quickPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        disableFocusHighlight(root);
        layoutHudCorner();
    }

    /** 关掉所有控件的系统默认焦点高亮（Android 8+），自己维护高亮样式。 */
    private static void disableFocusHighlight(View v) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.setDefaultFocusHighlightEnabled(false);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                disableFocusHighlight(g.getChildAt(i));
            }
        }
    }

    /** 引导页：宽屏（TV / 横屏）左侧教程、右侧连接操作与设置，一屏显示不滚动；窄屏仍用上下滚动 + 底部按钮条。 */
    private ViewGroup buildSetupPanel() {
        boolean wide = isWide();
        builtWide = wide;

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        panel.setBackground(UiKit.windowBg());

        // ---- 首页标题：LOGO + 名称 + 一句话说明 ----
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int logoSizeDp = wide ? 34 : 40;
        View logo = UiKit.logo(this, logoSizeDp);
        int logoSize = dp(logoSizeDp);
        LinearLayout.LayoutParams logoLp = UiKit.lp(logoSize, logoSize);
        logoLp.rightMargin = dp(10);
        header.addView(logo, logoLp);
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(UiKit.text(this, "MuMuLink 接收端", wide ? 17.5f : 19.5f, UiKit.TEXT, true));
        TextView subtitle = UiKit.text(this, "把掌机的画面和声音，无线投到这台电视 / 大屏", 11.5f, UiKit.TEXT_DIM, false);
        LinearLayout.LayoutParams subLp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        titleCol.addView(subtitle, subLp);
        header.addView(titleCol, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // ---- 引导区：左图右文，文字列 = 步骤条 / 标题 / 正文 / 提示框 / 手动翻页 ----
        guideBox = new LinearLayout(this);
        guideBox.setOrientation(LinearLayout.VERTICAL);

        guideArt = new GuideArtView(this);
        guideTextCol = new LinearLayout(this);
        guideTextCol.setOrientation(LinearLayout.VERTICAL);

        stepRail = new StepRailView(this);
        guideTextCol.addView(stepRail, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        guideTitle = UiKit.text(this, "", 16.5f, UiKit.TEXT, true);
        LinearLayout.LayoutParams tlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(6);
        guideTextCol.addView(guideTitle, tlp);
        guideBody = UiKit.text(this, "", 12.5f, UiKit.TEXT_DIM, false);
        guideBody.setLineSpacing(0, 1.3f);
        LinearLayout.LayoutParams blp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(5);
        guideTextCol.addView(guideBody, blp);

        // 提示框：左侧 3dp 蓝条 + 深色圆角底（对应 PC 端 TipBox）
        LinearLayout tipRow = new LinearLayout(this);
        tipRow.setOrientation(LinearLayout.HORIZONTAL);
        View tipBar = new View(this);
        tipBar.setBackgroundColor(UiKit.ACCENT);
        tipRow.addView(tipBar, UiKit.lp(dp(3), ViewGroup.LayoutParams.MATCH_PARENT));
        tipText = UiKit.text(this, "", 11.5f, UiKit.TEXT, false);
        tipText.setLineSpacing(0, 1.2f);
        tipText.setBackground(UiKit.roundRect(UiKit.SECTION, dp(6), 0, 0));
        tipText.setPadding(dp(10), dp(7), dp(10), dp(7));
        tipRow.addView(tipText, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams tipLp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(8);
        guideTextCol.addView(tipRow, tipLp);

        // 手动翻页：点「上一步 / 下一步」后关闭倒计时自动翻页（宽屏固定在左下角，不跟着文字滚）
        guideNav = new LinearLayout(this);
        guideNav.setOrientation(LinearLayout.HORIZONTAL);
        guideNav.setGravity(Gravity.CENTER_VERTICAL);
        btnPrev = UiKit.smallButton(this, "◀ 上一步");
        btnNext = UiKit.smallButton(this, "下一步 ▶");
        guideNav.addView(btnPrev, UiKit.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, dp(6), 0));
        guideNav.addView(btnNext);
        guideModeLabel = UiKit.text(this, "", 10.5f, UiKit.HINT, false);
        LinearLayout.LayoutParams mlp = UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = dp(8);
        guideNav.addView(guideModeLabel, mlp);
        btnPrev.setOnClickListener(v -> manualStep(-1));
        btnNext.setOnClickListener(v -> manualStep(1));

        // ---- 连接操作控件：自动刷新的设备列表 + 状态 + 4 段式地址 + 端口 ----
        listLabel = UiKit.text(this, "发现的设备（自动刷新）", 13.5f, UiKit.TEXT, true);

        deviceList = new RowListView(this);
        deviceList.setListener(this::onPickDevice);
        deviceList.setEmptyText("正在自动搜索掌机…\n每 4 秒刷新一次，发现会自动出现在这里");

        scanStatus = UiKit.text(this, "", 11.5f, UiKit.TEXT_DIM, false);
        ipLabel = UiKit.text(this, "掌机地址", 11.5f, UiKit.TEXT_DIM, false);

        // 4 段式 IP：前两段 192 / 168 已填好，后面接 :端口（默认 5555）
        ip1 = ipBox("192", 3);
        ip2 = ipBox("168", 3);
        ip3 = ipBox("", 3);
        ip4 = ipBox("", 3);
        portInput = ipBox("5555", 5);
        portInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        portInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_SEND) {
                manualConnect();
                return true;
            }
            return false;
        });
        linkIpNext(ip1, ip2);
        linkIpNext(ip2, ip3);
        linkIpNext(ip3, ip4);
        linkIpNext(ip4, portInput);

        Button btnRefresh = UiKit.smallButton(this, "刷新");
        btnRefresh.setOnClickListener(v -> startScanner());

        LinearLayout listHead = new LinearLayout(this);
        listHead.setOrientation(LinearLayout.HORIZONTAL);
        listHead.setGravity(Gravity.CENTER_VERTICAL);
        listHead.addView(listLabel, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        listHead.addView(btnRefresh, UiKit.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(8), 0, 0, 0));

        Button btnSettings = UiKit.button(this, "设置", false);
        Button btnHelp = UiKit.button(this, "使用说明", false);
        btnConnect = UiKit.button(this, "连接", true);
        btnSettings.setOnClickListener(v -> openSettings());
        btnHelp.setOnClickListener(v -> openHelp());
        btnConnect.setOnClickListener(v -> connectFromSelection());

        LinearLayout ipRow = new LinearLayout(this);
        ipRow.setOrientation(LinearLayout.HORIZONTAL);
        ipRow.setGravity(Gravity.CENTER_VERTICAL);
        ipRow.addView(ip1, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ipRow.addView(ipDot("."), UiKit.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(3), 0, dp(3), 0));
        ipRow.addView(ip2, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ipRow.addView(ipDot("."), UiKit.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(3), 0, dp(3), 0));
        ipRow.addView(ip3, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ipRow.addView(ipDot("."), UiKit.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(3), 0, dp(3), 0));
        ipRow.addView(ip4, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ipRow.addView(ipDot(":"), UiKit.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(3), 0, dp(3), 0));
        ipRow.addView(portInput, UiKit.lp(dp(46), ViewGroup.LayoutParams.WRAP_CONTENT));

        if (wide) {
            // ---- 宽屏：左列教程（说明太长时可以上下滚，翻页行固定在底部）+ 右列连接操作面板（固定宽度）----
            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            left.setPadding(dp(16), dp(12), dp(6), dp(12));
            left.addView(header);
            // 引导块放在滚动容器里：一屏放得下就垂直居中，放不下（文字长）就能滚动看全
            ScrollView gsv = new ScrollView(this);
            gsv.setFillViewport(true);
            gsv.setVerticalScrollBarEnabled(true);
            gsv.setScrollbarFadingEnabled(true);
            gsv.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
            gsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            guideScroll = gsv;
            guideHost = new LinearLayout(this);
            guideHost.setOrientation(LinearLayout.VERTICAL);
            guideHost.setGravity(Gravity.CENTER_VERTICAL);
            gsv.addView(guideHost, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams gwlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            gwlp.topMargin = dp(8);
            left.addView(gsv, gwlp);
            LinearLayout.LayoutParams nlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = dp(8);
            left.addView(guideNav, nlp);
            panel.addView(left, UiKit.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setBackground(UiKit.panelBg(this, 14));
            right.setPadding(dp(12), dp(12), dp(12), dp(12));
            LinearLayout.LayoutParams rplp = new LinearLayout.LayoutParams(dp(316),
                    ViewGroup.LayoutParams.MATCH_PARENT);
            rplp.setMargins(0, dp(12), dp(14), dp(12));
            panel.addView(right, rplp);

            right.addView(listHead);
            LinearLayout.LayoutParams slp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(6);
            right.addView(deviceList, slp);
            LinearLayout.LayoutParams sclp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sclp.topMargin = dp(6);
            right.addView(scanStatus, sclp);
            LinearLayout.LayoutParams iplp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            iplp.topMargin = dp(12);
            right.addView(ipLabel, iplp);
            LinearLayout.LayoutParams irlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            irlp.topMargin = dp(4);
            right.addView(ipRow, irlp);
            View spacer = new View(this);
            right.addView(spacer, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);
            // 窄面板里三个按钮挤一行会截字：说明 + 设置一行，「连接」单独一行撑满（主按钮更显眼）
            btnRow.addView(btnHelp, UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams sblp = UiKit.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            sblp.leftMargin = dp(8);
            btnRow.addView(btnSettings, sblp);
            LinearLayout.LayoutParams brlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            brlp.topMargin = dp(10);
            right.addView(btnRow, brlp);
            LinearLayout.LayoutParams cblp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cblp.topMargin = dp(8);
            right.addView(btnConnect, cblp);
        } else {
            // ---- 窄屏：上下滚动，底部按钮条固定在屏幕最下方 ----
            ScrollView sv = new ScrollView(this);
            sv.setFillViewport(true);
            sv.setBackground(UiKit.windowBg());

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(16), dp(12), dp(16), dp(12));
            sv.addView(box, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.addView(sv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            guideScroll = sv;
            guideHost = null;
            box.addView(header);
            LinearLayout.LayoutParams gbp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            gbp.topMargin = dp(12);
            box.addView(guideBox, gbp);
            // 窄屏整页都能滚，翻页行跟在说明后面
            LinearLayout.LayoutParams nlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = dp(10);
            box.addView(guideNav, nlp);

            View div = new View(this);
            div.setBackgroundColor(UiKit.LINE);
            LinearLayout.LayoutParams dlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
            dlp.topMargin = dp(12);
            box.addView(div, dlp);

            LinearLayout.LayoutParams llp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(12);
            box.addView(listHead, llp);
            LinearLayout.LayoutParams slp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(6);
            box.addView(deviceList, slp);
            LinearLayout.LayoutParams sclp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sclp.topMargin = dp(6);
            box.addView(scanStatus, sclp);
            LinearLayout.LayoutParams iplp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            iplp.topMargin = dp(10);
            box.addView(ipLabel, iplp);
            LinearLayout.LayoutParams irlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            irlp.topMargin = dp(4);
            box.addView(ipRow, irlp);

            // 底部按钮条：上面一条细分割线 + 渐变小条，浮在内容之上
            LinearLayout bottomWrap = new LinearLayout(this);
            bottomWrap.setOrientation(LinearLayout.VERTICAL);
            View bottomLine = new View(this);
            bottomLine.setBackgroundColor(UiKit.LINE);
            bottomWrap.addView(bottomLine, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

            LinearLayout bottom = new LinearLayout(this);
            bottom.setOrientation(LinearLayout.HORIZONTAL);
            bottom.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            bottom.setBackground(UiKit.barBg());
            bottom.setPadding(dp(16), 0, dp(16), 0);
            bottom.addView(btnHelp, UiKit.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, dp(10), 0));
            bottom.addView(btnSettings, UiKit.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, dp(10), 0));
            bottom.addView(btnConnect);
            bottomWrap.addView(bottom, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(58)));
            panel.addView(bottomWrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        rebuildGuideLayout();
        updateGuide();
        return panel;
    }

    /** 宽窄布局切换（横竖屏）时整体重建引导页，保留显示状态。 */
    private void rebuildSetupPanel() {
        int vis = setupPanel.getVisibility();
        int idx = root.indexOfChild(setupPanel);
        root.removeView(setupPanel);
        setupPanel = buildSetupPanel();
        setupPanel.setVisibility(vis);
        root.addView(setupPanel, idx, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (vis == View.VISIBLE) {
            startScanner();
            restartGuideTick();
        }
    }

    private boolean isWide() {
        return getResources().getConfiguration().screenWidthDp >= 560;
    }

    /** 上方是插画、下方是说明（宽屏插画居中放大一点、放在滚动盒子里，窄屏占满宽度）。 */
    private void rebuildGuideLayout() {
        if (guideBox == null) return;
        guideBox.removeAllViews();
        guideBox.setOrientation(LinearLayout.VERTICAL);
        boolean wide = isWide();
        if (wide) {
            // 宽屏插画收小一点（244dp），一屏能完整放下插画 + 文字 + 翻页行；文字再长也能滚
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(244),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.gravity = Gravity.CENTER_HORIZONTAL;
            guideBox.addView(guideArt, alp);
            LinearLayout.LayoutParams tlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(6);
            guideBox.addView(guideTextCol, tlp);
            // 宽屏把引导块挂到滚动盒子里（旧面板重建时它还在 guideHost 里，先摘下来）
            if (guideHost != null) {
                if (guideBox.getParent() == guideHost) guideHost.removeView(guideBox);
                guideHost.addView(guideBox, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        } else {
            guideBox.addView(guideArt, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams tlp = UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(10);
            guideBox.addView(guideTextCol, tlp);
        }
    }

    /** 地址输入小框（纯数字、居中、最多 maxLen 位）。 */
    private EditText ipBox(String initial, int maxLen) {
        EditText e = new EditText(this);
        e.setText(initial);
        e.setTextColor(UiKit.TEXT);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        e.setGravity(Gravity.CENTER);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLen)});
        e.setBackground(UiKit.roundRect(UiKit.FIELD, dp(6), Math.max(1, dp(1)), UiKit.LINE));
        e.setPadding(dp(2), dp(8), dp(2), dp(8));
        e.setMinimumWidth(0);
        e.setMinimumHeight(dp(38));
        return e;
    }

    private TextView ipDot(String s) {
        return UiKit.text(this, s, 14f, UiKit.TEXT_DIM, true);
    }

    /** 每段只允许 1～254：输超了自动退回上一笔合法内容；填满 3 位自动跳到下一格。 */
    private void linkIpNext(EditText cur, EditText next) {
        final String[] prev = {cur.getText().toString()};
        cur.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                String v = s.toString().trim();
                if (!v.isEmpty()) {
                    int n;
                    try { n = Integer.parseInt(v); } catch (NumberFormatException e) { n = -1; }
                    if (n < 1 || n > 254) {
                        cur.setText(prev[0]);
                        if (cur.getText().length() > 0) cur.setSelection(cur.getText().length());
                        return;
                    }
                }
                prev[0] = v;
                if (v.length() == 3 && next != null) next.requestFocus();
            }
        });
    }

    private int dp(int v) {
        return UiKit.dp(this, v);
    }

    // ================= 引导页逻辑 =================

    /** 状态栏前缀「本机 192.168.x.x · 」：方便和电脑上显示的地址核对是不是同一个网段。 */
    private String scanPrefix() {
        String self = LanScan.localIp();
        return (self == null || self.isEmpty()) ? "" : Lang.f("本机 {0} · ", self);
    }

    private void updateGuide() {
        if (guideStep < 0) guideStep = 0;
        if (guideStep >= DIRECT_STEPS.length) guideStep = DIRECT_STEPS.length - 1;
        Step s = DIRECT_STEPS[guideStep];
        guideStepDuration = durationFor(s);
        guideStepStart = SystemClock.uptimeMillis();
        guideArt.setKind(s.art);
        guideArt.setPhase(0f);
        stepRail.setStep(guideStep + 1, DIRECT_STEPS.length, s.deviceSide, s.pill);
        stepRail.setProgress(0f, guideAuto ? remainSeconds(0) : -1);
        guideTitle.setText(Lang.tr(s.title));
        guideBody.setText(Lang.tr(s.body));
        tipText.setText(Lang.tr(s.tip));
        if (guideModeLabel != null) {
            guideModeLabel.setText(Lang.tr(guideAuto ? "自动翻页中" : "手动翻页"));
        }
        // 换了步骤就回到顶部，不要停在上一篇滚到一半的位置
        if (guideScroll != null) guideScroll.scrollTo(0, 0);
    }

    /** 手动翻页：点「上一步 / 下一步」后关闭倒计时自动翻页，只保留手动翻页。 */
    private void manualStep(int delta) {
        guideAuto = false;
        int n = DIRECT_STEPS.length;
        guideStep = ((guideStep + delta) % n + n) % n;
        updateGuide();
        restartGuideTick();
    }

    // ---- 引导自动翻页（倒计时循环，不用手动点） ----

    private static final long GUIDE_MIN_MS = 4000;
    private static final long GUIDE_MAX_MS = 8000;

    /** 每一步停留时长：按字数算（字多停久一点），夹在 4～8 秒。 */
    private static long durationFor(Step s) {
        long ms = 3200L + 50L * (s.title.length() + s.body.length());
        return Math.max(GUIDE_MIN_MS, Math.min(GUIDE_MAX_MS, ms));
    }

    private int remainSeconds(long elapsed) {
        return Math.max(1, (int) Math.ceil((guideStepDuration - elapsed) / 1000.0));
    }

    /** 引导页是否正在显示（不在播放、不在设置页、没退出）。 */
    private boolean guideVisible() {
        return setupPanel != null && setupPanel.getVisibility() == View.VISIBLE
                && (settingsPage == null || settingsPage.getVisibility() != View.VISIBLE)
                && (helpPage == null || helpPage.getVisibility() != View.VISIBLE)
                && !isFinishing();
    }

    private void restartGuideTick() {
        handler.removeCallbacks(guideTick);
        if (guideBox == null || !guideVisible()) return;
        Step s = DIRECT_STEPS[Math.max(0, Math.min(DIRECT_STEPS.length - 1, guideStep))];
        guideStepStart = SystemClock.uptimeMillis();
        guideStepDuration = durationFor(s);
        stepRail.setProgress(0f, guideAuto ? remainSeconds(0) : -1);
        guideArt.setPhase(0f);
        handler.postDelayed(guideTick, 60);
    }

    /** 60ms 刷一次进度：自动模式倒计时填满就翻下一步（最后接回第一步）；手动模式不倒计时、不翻页，只让插画缓慢流动。 */
    private final Runnable guideTick = new Runnable() {
        @Override
        public void run() {
            if (!guideVisible()) return;
            long elapsed = SystemClock.uptimeMillis() - guideStepStart;
            if (guideAuto) {
                if (elapsed >= guideStepDuration) {
                    guideStep = (guideStep + 1) % DIRECT_STEPS.length;
                    updateGuide();
                    elapsed = SystemClock.uptimeMillis() - guideStepStart;
                }
                float p = guideStepDuration <= 0 ? 0f : Math.min(1f, elapsed / (float) guideStepDuration);
                stepRail.setProgress(p, remainSeconds(elapsed));
                guideArt.setPhase(p);
            } else {
                float p = (elapsed % 4000L) / 4000f;
                stepRail.setProgress(0f, -1);
                guideArt.setPhase(p);
            }
            handler.postDelayed(this, 60);
        }
    };

    private void startScanner() {
        deviceSig = "";
        lastPick = -1;
        scanStatus.setTextColor(UiKit.TEXT_DIM);
        scanStatus.setText(scanPrefix() + Lang.tr("正在自动搜索掌机…"));
        lanScan.stop();
        lanScan.start(this::onDirectHosts);
    }

    private void onDirectHosts(List<String> hosts) {
        handler.post(() -> {
            if (setupPanel.getVisibility() != View.VISIBLE) return;
            String now = new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                    .format(new java.util.Date());
            StringBuilder sig = new StringBuilder();
            for (String h : hosts) sig.append(h).append('|');
            String s = sig.toString();
            if (s.equals(deviceSig)) {
                // 列表没变也要刷一下时间，让用户看到一直在自动刷新
                if (hosts.isEmpty()) {
                    scanStatus.setText(scanPrefix() + Lang.f("自动搜索中 · {0} 刚刚刷新", now));
                }
                return;
            }
            deviceSig = s;

            directHosts.clear();
            directHosts.addAll(hosts);
            List<String> rows = new ArrayList<>();
            for (String h : hosts) rows.add(Lang.f("{0}（掌机 · 点一下选中）", h));
            lastPick = -1;
            deviceList.setRows(rows);
            if (hosts.isEmpty()) {
                scanStatus.setText(scanPrefix() + Lang.f("自动搜索中 · {0} 刚刚刷新", now));
            } else {
                scanStatus.setText(Lang.f("找到 {0} 台可连的掌机：点一下选中，再点右下角「连接」", hosts.size()));
            }
        });
    }

    private void onPickDevice(int idx) {
        if (idx == lastPick) {
            connectFromSelection();
            return;
        }
        lastPick = idx;
    }

    private void connectFromSelection() {
        int sel = deviceList.getSelectedIndex();
        if (sel >= 0 && sel < directHosts.size()) {
            connectTo(directHosts.get(sel), Player.DEFAULT_DIRECT_PORT);
            return;
        }
        String s = ipRaw();
        if (s.isEmpty()) {
            scanStatus.setTextColor(UiKit.WARN);
            scanStatus.setText(Lang.tr("先在列表里点一台设备选中，或填好地址，再点右下角「连接」"));
            handler.postDelayed(() -> scanStatus.setTextColor(UiKit.TEXT_DIM), 2500);
            return;
        }
        manualConnect();
    }

    /** 把 4 格地址拼成 192.168.x.x；有任何一格没填返回空串。 */
    private String ipRaw() {
        String a = ip1.getText().toString().trim();
        String b = ip2.getText().toString().trim();
        String c = ip3.getText().toString().trim();
        String d = ip4.getText().toString().trim();
        if (a.isEmpty() || b.isEmpty() || c.isEmpty() || d.isEmpty()) return "";
        return a + "." + b + "." + c + "." + d;
    }

    private void manualConnect() {
        String a = ip1.getText().toString().trim();
        String b = ip2.getText().toString().trim();
        String c = ip3.getText().toString().trim();
        String d = ip4.getText().toString().trim();
        if (a.isEmpty() || b.isEmpty() || c.isEmpty() || d.isEmpty()
                || !ipSegOk(a) || !ipSegOk(b) || !ipSegOk(c) || !ipSegOk(d)) {
            scanStatus.setTextColor(UiKit.WARN);
            scanStatus.setText(Lang.tr("地址要 4 段都填好（每段 1～254，例如 192.168.0.105）"));
            handler.postDelayed(() -> scanStatus.setTextColor(UiKit.TEXT_DIM), 2500);
            return;
        }
        int port = Player.DEFAULT_DIRECT_PORT;
        try {
            int p = Integer.parseInt(portInput.getText().toString().trim());
            if (p > 0 && p <= 65535) port = p;
        } catch (NumberFormatException ignored) {
        }
        connectTo(a + "." + b + "." + c + "." + d, port);
    }

    private static boolean ipSegOk(String seg) {
        try {
            int v = Integer.parseInt(seg);
            return v >= 1 && v <= 254;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private void showSetup() {
        currentState = Player.STATE_STOPPED;
        lastError = null;
        stateDetail = null;
        deviceSig = "";
        lastPick = -1;
        overlay.setVisibility(View.GONE);
        hudView.setVisibility(View.GONE);
        video.setVisibility(View.GONE);
        settingsPage.setVisibility(View.GONE);
        if (helpPage != null) helpPage.setVisibility(View.GONE);
        hideQuickPanel();
        setupPanel.setVisibility(View.VISIBLE);
        lanScan.stop();
        guideAuto = true;
        updateGuide();
        startScanner();
        restartGuideTick();
        handler.postDelayed(() -> {
            // 别默认聚焦地址输入框：那会把滚动条拉到下面、把顶部 LOGO / 标题顶出屏幕
            if (deviceList.getSelectedIndex() >= 0) deviceList.requestFocus();
            else if (btnConnect != null) btnConnect.requestFocus();
        }, 300);
    }

    private void connectTo(String host, int port) {
        if (host == null || host.trim().isEmpty()) return;
        host = host.trim();
        if (port <= 0) port = Player.DEFAULT_DIRECT_PORT;
        lanScan.stop();
        store.prefs().edit()
                .putString(D_HOST, host)
                .putInt(D_PORT, port)
                .putBoolean(D_AUTO, true)
                .apply();
        lastError = null;
        stateDetail = null;
        lastCodec = "";
        lastW = 0;
        lastH = 0;
        pcName = "";
        deviceSig = "";
        deviceList.clearFocus();
        ip1.clearFocus();
        ip2.clearFocus();
        ip3.clearFocus();
        ip4.clearFocus();
        portInput.clearFocus();
        setupPanel.setVisibility(View.GONE);
        settingsPage.setVisibility(View.GONE);
        handler.removeCallbacks(guideTick);
        video.setVisibility(View.VISIBLE);
        hudView.clearHistory();
        currentState = Player.STATE_CONNECTING;
        store.applyToPlayer(player);
        refreshOverlay();
        player.startDirect(host, port);
    }

    private void backToSetup() {
        hideQuickPanel();
        player.stop();
        store.prefs().edit().putBoolean(D_AUTO, false).apply();
        handler.postDelayed(this::showSetup, 50);
    }

    private void openSettings() {
        handler.removeCallbacks(guideTick);
        // 快捷设置可能改过参数，重建设置页内容，避免显示旧值
        settingsPage.refresh();
        settingsPage.setVisibility(View.VISIBLE);
    }

    /** 打开使用说明页（按当前语言重读一遍 assets 里的正文）。 */
    private void openHelp() {
        handler.removeCallbacks(guideTick);
        helpPage.refresh();
        helpPage.setVisibility(View.VISIBLE);
    }

    private void closeHelp() {
        helpPage.setVisibility(View.GONE);
        refreshOverlay();
        restartGuideTick();
    }

    private void showQuickPanel() {
        if (quickPanel != null) quickPanel.showPanel();
    }

    /** 播放中返回键 / 点「关闭」：抽屉向右滑出。 */
    private void hideQuickPanelAnimated() {
        if (quickPanel != null) quickPanel.hidePanel();
    }

    /** 直接收起（不播动画）：切页 / 断开 / 状态变化时用。 */
    private void hideQuickPanel() {
        if (quickPanel != null) quickPanel.hideImmediately();
    }

    // ================= 设置生效 =================

    private void applySettingsToViews() {
        store.applyToPlayer(player);
        if (video != null) {
            video.applySettings(store.fsr, store.fsrSharp, store.interpMode, store.flowQuality,
                    store.targetFps, store.sharp, store.scaleMode, store.bright, store.contrast, store.sat);
        }
        hudVisible = store.hud;
        layoutHudCorner();
        refreshOverlay();
    }

    private void layoutHudCorner() {
        if (hudView == null) return;
        FrameLayout.LayoutParams hp = (FrameLayout.LayoutParams) hudView.getLayoutParams();
        int g;
        switch (store.hudCorner) {
            case 1: g = Gravity.TOP | Gravity.END; break;
            case 2: g = Gravity.BOTTOM | Gravity.START; break;
            case 3: g = Gravity.BOTTOM | Gravity.END; break;
            default: g = Gravity.TOP | Gravity.START; break;
        }
        hp.gravity = g;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        hp.width = Math.min(dp(340), screenW - dp(24));
        hp.setMargins(dp(12), dp(12), dp(12), dp(12));
        hudView.setLayoutParams(hp);
    }

    @Override
    public void onChanged() {
        applySettingsToViews();
    }

    @Override
    public void onCloseRequested() {
        settingsPage.setVisibility(View.GONE);
        refreshOverlay();
        restartGuideTick();
    }

    @Override
    public void onOpenHelp() {
        openHelp();
    }

    // ================= 返回键 / 遥控器 =================

    @Override
    public void onBackPressed() {
        // 说明页是从设置页 / 引导页里盖上去的，必须最先判，否则返回键会先关掉后面那层
        if (helpPage != null && helpPage.getVisibility() == View.VISIBLE) {
            closeHelp();
            return;
        }
        if (quickPanel.getVisibility() == View.VISIBLE) {
            store.save();
            hideQuickPanelAnimated();
            return;
        }
        if (settingsPage.getVisibility() == View.VISIBLE) {
            store.save();
            settingsPage.setVisibility(View.GONE);
            refreshOverlay();
            restartGuideTick();
            return;
        }
        if (setupPanel.getVisibility() != View.VISIBLE) {
            if (currentState == Player.STATE_PLAYING) {
                // 投射中按返回键：弹出快捷设置，不直接断开
                showQuickPanel();
            } else {
                backToSetup();
            }
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // 说明页开着：上下 / 翻页键用来滚正文，别漏到底下当手柄键用
        if (helpPage != null && helpPage.getVisibility() == View.VISIBLE
                && helpPage.handleKeyEvent(event)) {
            return true;
        }
        // 快捷设置弹出时，方向键 / OK 键全部由面板自己处理（触摸模式下系统焦点不可靠）
        if (quickPanel != null && quickPanel.isShowing()) {
            int kc = event.getKeyCode();
            int action = event.getAction();
            if (action == KeyEvent.ACTION_DOWN) {
                if (quickPanel.handleKeyDown(kc)) return true;
            } else if (action == KeyEvent.ACTION_UP) {
                if (event.getRepeatCount() == 0 && quickPanel.handleKeyUp(kc)) return true;
                switch (kc) {
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        return true; // 长按重复的抬起也吞掉，避免落到底下画面触发隐藏 HUD
                    default:
                        break;
                }
            }
        }
        if (setupPanel.getVisibility() != View.VISIBLE
                && settingsPage.getVisibility() != View.VISIBLE
                && quickPanel.getVisibility() != View.VISIBLE
                && helpPage.getVisibility() != View.VISIBLE
                && currentState == Player.STATE_PLAYING) {
            int kc = event.getKeyCode();
            if (event.getAction() == KeyEvent.ACTION_UP && event.getRepeatCount() == 0
                    && (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER
                    || kc == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || kc == KeyEvent.KEYCODE_SPACE)) {
                toggleHud();
                return true;
            }
            // 纯看画面时把方向键自己吞掉：不进系统焦点体系，避免退出触摸模式 / 弹出系统高亮遮罩
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT
                    || kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void toggleHud() {
        hudVisible = !hudVisible;
        refreshOverlay();
    }

    // ================= Player 回调（后台线程 → 主线程） =================

    @Override
    public void onDecodeSurface(Surface s) {
        runOnUiThread(() -> {
            if (player != null) player.setSurface(s);
        });
    }

    @Override
    public void onState(int state, String detail) {
        handler.post(() -> {
            currentState = state;
            stateDetail = detail;
            if (state == Player.STATE_PLAYING) {
                lastError = null;
            } else {
                hideQuickPanel();
            }
            // 重新拉流 / 重连：丢掉光流历史，免得拿断开前后的画面算运动
            if (state != Player.STATE_PLAYING && video != null) video.resetFlow();
            refreshOverlay();
        });
    }

    @Override
    public void onStreamInfo(int width, int height, String codec, String pcName) {
        final String c = (codec == null || codec.isEmpty()) ? "none" : codec;
        final String name = pcName == null ? "" : pcName;
        handler.post(() -> {
            if (!name.isEmpty()) this.pcName = name;
            if (!c.equals(lastCodec)) lastError = null;
            lastCodec = c;
            if (width > 0 && height > 0) {
                lastW = width;
                lastH = height;
                video.setSourceSize(width, height);
            }
            refreshOverlay();
        });
    }

    @Override
    public void onStats(Player.Stats st) {
        handler.post(() -> {
            lastStats = st;
            if (hudView.getVisibility() == View.VISIBLE) refreshHud();
        });
    }

    @Override
    public void onError(String message) {
        handler.post(() -> {
            lastError = message;
            refreshOverlay();
        });
    }

    // ================= 遮罩 / HUD =================

    private void refreshOverlay() {
        if (setupPanel.getVisibility() == View.VISIBLE
                || settingsPage.getVisibility() == View.VISIBLE
                || (helpPage != null && helpPage.getVisibility() == View.VISIBLE)) {
            overlay.setVisibility(View.GONE);
            hudView.setVisibility(View.GONE);
            return;
        }
        String text = null;
        if (lastError != null) {
            text = lastError;
        } else if (currentState == Player.STATE_CONNECTING) {
            text = stateDetail != null ? stateDetail : Lang.tr("正在连接掌机…");
        } else if (currentState == Player.STATE_WAIT_STREAM) {
            text = stateDetail != null ? stateDetail : Lang.tr("已连接掌机，正在获取画面…");
        } else if (currentState == Player.STATE_RECONNECTING) {
            text = stateDetail != null ? stateDetail
                    : Lang.tr("连接断开了，正在重连…\n按返回键可重新选择掌机");
        }
        if (text == null) {
            overlay.setVisibility(View.GONE);
        } else {
            overlay.setText(Lang.tr(text));
            overlay.setVisibility(View.VISIBLE);
        }
        if (hudVisible && store.hud && currentState == Player.STATE_PLAYING) {
            refreshHud();
            hudView.setVisibility(View.VISIBLE);
        } else {
            hudView.setVisibility(View.GONE);
        }
    }

    private void refreshHud() {
        StringBuilder fg = new StringBuilder();
        boolean flowLive = video != null && video.isFlowLive();
        if (store.interpMode == 2 && video != null) {
            if (!video.isEs3Available()) {
                fg.append(Lang.tr("补帧 帧混合（本机不支持光流）"));
            } else if (flowLive) {
                fg.append(Lang.f("补帧 光流 {0}ms+{1}ms",
                        String.format(Locale.US, "%.1f", video.flowMs()),
                        String.format(Locale.US, "%.1f", video.warpMs())));
            } else {
                fg.append(Lang.tr("补帧 光流"));
            }
        } else if (store.interpMode == 1) {
            fg.append(Lang.tr("补帧 帧混合"));
        } else {
            fg.append(Lang.tr("补帧 关"));
        }
        fg.append(" · ").append(Lang.tr(store.fsr ? "超分 FSR" : "超分 关"));
        if (!store.fsr && store.sharp > 0) fg.append(Lang.f(" · 清晰度 {0}", store.sharp));
        if (store.interpMode != 0 && store.targetFps > 0) {
            fg.append(Lang.f(" · 目标 {0}", store.targetFps));
        }
        String codecDisp = "hevc".equals(lastCodec) ? "H.265" : "avc".equals(lastCodec) ? "H.264" : "-";
        StringBuilder cfg = new StringBuilder();
        cfg.append(codecDisp).append(' ')
                .append(String.format(Locale.US, "%.0f", (double) store.bitrateMbps)).append(" Mbps ")
                .append(store.maxFps).append(" fps");
        if (store.maxSize > 0) cfg.append(" · ≤").append(store.maxSize);
        if (store.fsr) cfg.append(Lang.tr(" · 超分"));
        if (store.interpMode != 0) cfg.append(Lang.tr(store.interpMode == 2 ? " · 光流" : " · 补帧"));
        double out = video != null ? video.displayFps() : 0;
        hudView.setData(lastStats, lastW, lastH, fg.toString(), cfg.toString(), out);
    }

    @Override
    public void onLanguageChanged() {
        // 语言变了：重建一次界面（文字是在建视图时取的，和 PC 端重启进程同理）
        store.save();
        recreate();
    }

    // ================= 直连模式需要的资源 =================

    @Override
    public KeyPair adbKeys() throws Exception {
        return AdbKeys.loadOrCreate(store.prefs());
    }

    @Override
    public byte[] serverJar() throws Exception {
        byte[] cached = serverJarCache;
        if (cached != null) return cached;
        try (InputStream in = getAssets().open("scrcpy-server")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(800 * 1024);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            cached = bos.toByteArray();
        }
        serverJarCache = cached;
        return cached;
    }
}
