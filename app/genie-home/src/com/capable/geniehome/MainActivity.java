package com.capable.geniehome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure Native 60fps Android Bento Desktop for Tmall Genie (MT8167, 1024x600).
 * Zero WebView on the home screen -> ~15-20MB RAM instead of ~140MB Chromium WebView.
 */
public class MainActivity extends Activity {

    private static final String PREFS = "genie_native_home";
    private static final String KEY_TILE_ORDER = "tile_order_v1";
    private static final String KEY_SLIDE_PAUSED = "slide_paused";
    private static final String KEY_SLIDE_PRIVACY = "slide_privacy";

    private static MainActivity activeInstance;

    // Status bar views
    private TextView sbCapclip, sbVpn, sbCpu, sbNet, sbWifi, sbBright, sbVol;

    // Left card views (Clock, Weather, News, Telemetry, Bars)
    private TextView tvClock, tvAlarmPill, tvDate, tvWeather, tvNews;
    private TextView chipWifi, chipBright, chipUptime, chipKcal, chipVoice, chipChats;
    private View barCpuFill, barRamFill, barDiskFill;
    private TextView barCpuVal, barRamVal, barDiskVal, tvVolNum;

    // Center card views (AI Assistant)
    private TextView tvModelBadge, btnIntIn, btnIntOut;
    private ScrollView chatScroll;
    private LinearLayout chatList;
    private TextView liveSubtitleView;

    // Right card views (Media + Memory)
    private TextView tvMediaState, tvMediaTitle, tvMediaPkg, btnPlayPause;
    private LinearLayout memList;

    // Bottom-left Photo Slideshow
    private ImageView ivSlide;
    private TextView tvSlideInfo, btnSlidePause, btnSlidePrivacy;
    private LinearLayout slidePrivacyMask;

    // Bottom-right Tiles
    private LinearLayout tileGridRoot;
    private final List<String> tileOrder = new ArrayList<>();
    private String swapSelectedId = null;

    // Cached state
    private JSONObject lastWeather = null;
    private JSONArray lastNews = null;
    private int newsIndex = 0;
    private boolean interceptInput = false;
    private boolean interceptOutput = false;
    private boolean mediaPlaying = false;
    private long mediaLockUntil = 0;
    private int currentVolPct = 50;
    private String lastChatSig = "";

    private final List<JSONObject> galleryItems = new ArrayList<>();
    private int slideIndex = 0;
    private boolean slidePaused = false;
    private boolean slidePrivacy = false;

    private boolean active = false;

    private static class TileDef {
        final String id, icon, label;
        final int bg, border;

        TileDef(String id, String icon, String label, int bg, int border) {
            this.id = id;
            this.icon = icon;
            this.label = label;
            this.bg = bg;
            this.border = border;
        }
    }

    private final Map<String, TileDef> tileDefs = new HashMap<>();

    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            Date now = new Date();
            if (tvClock != null) {
                tvClock.setText(new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(now));
            }
            if (tvDate != null) {
                tvDate.setText(new SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(now));
            }
            UiKit.MAIN.postDelayed(this, 1000);
        }
    };

    private final Runnable dashboardPoll = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            fetchDashboard();
            UiKit.MAIN.postDelayed(this, 5000);
        }
    };

    private final Runnable newsTick = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            rotateNews();
            UiKit.MAIN.postDelayed(this, 6000);
        }
    };

    private final Runnable slideTick = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            if (!slidePaused && !slidePrivacy && galleryItems.size() > 1) {
                slideIndex = (slideIndex + 1) % galleryItems.size();
                renderSlide();
            }
            UiKit.MAIN.postDelayed(this, 5000);
        }
    };

    private final Runnable galleryPoll = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            fetchGallery();
            UiKit.MAIN.postDelayed(this, 20000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LocalControlServer.start(this);
        RtspServerService.ensureStarted(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUI();

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        slidePaused = sp.getBoolean(KEY_SLIDE_PAUSED, false);
        slidePrivacy = sp.getBoolean(KEY_SLIDE_PRIVACY, false);

        initTileDefs();
        loadTileOrder();
        buildUi();
    }

    private void initTileDefs() {
        addTile("console", "🤖", "控制台", 0x332563EB, 0x6660A5FA);
        addTile("lxmusic", "🎵", "洛雪音乐", 0x3310B981, 0x6634D399);
        addTile("bili", "📺", "B站", 0x33EC4899, 0x66F472B6);
        addTile("youtube", "▶", "YouTube", 0x33EF4444, 0x66F87171);
        addTile("clash", "🛡", "Clash", 0x33F59E0B, 0x66FBBF24);
        addTile("capclip", "📋", "Capclip", 0x3306B6D4, 0x6622D3EE);
        addTile("camera", "📷", "拍照", 0x338B5CF6, 0x66A78BFA);
        addTile("gallery", "🖼", "相册", 0x3314B8A6, 0x662DD4BF);
        addTile("voiceprint", "🎙", "声纹", 0x336366F1, 0x66818CF8);
        addTile("stock_home", "🏠", "原厂桌面", 0x33F97316, 0x66FB923C);
        addTile("all_apps", "📦", "全部应用", 0x3364748B, 0x6694A3B8);
        addTile("settings", "⚙", "设置", 0x33475569, 0x6694A3B8);
    }

    private void addTile(String id, String icon, String label, int bg, int border) {
        tileDefs.put(id, new TileDef(id, icon, label, bg, border));
    }

    private void loadTileOrder() {
        List<String> defaults = Arrays.asList(
                "console", "lxmusic", "bili", "youtube", "clash", "capclip",
                "camera", "gallery", "voiceprint", "stock_home", "all_apps", "settings"
        );
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String saved = sp.getString(KEY_TILE_ORDER, "");
        tileOrder.clear();
        if (!saved.isEmpty()) {
            for (String s : saved.split(",")) {
                if (tileDefs.containsKey(s) && !tileOrder.contains(s)) {
                    tileOrder.add(s);
                }
            }
        }
        for (String d : defaults) {
            if (!tileOrder.contains(d)) tileOrder.add(d);
        }
    }

    private void saveTileOrder() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tileOrder.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(tileOrder.get(i));
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TILE_ORDER, sb.toString()).apply();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.C_BG);
        // Leave 42px at bottom so the 36px floating NavBarService never overlaps cards
        root.setPadding(10, 4, 10, 42);

        // 1. Top 24px Status Bar
        root.addView(buildStatusBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 26));

        // 2. Top Bento Row (3 cards)
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.68f);
        trLp.topMargin = 6;

        LinearLayout leftCard = buildClockTelemetryCard();
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.06f);
        topRow.addView(leftCard, lLp);

        LinearLayout centerCard = buildAiChatCard();
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.14f);
        cLp.leftMargin = 8;
        topRow.addView(centerCard, cLp);

        LinearLayout rightCard = buildMediaMemoryCol();
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.92f);
        rLp.leftMargin = 8;
        topRow.addView(rightCard, rLp);

        root.addView(topRow, trLp);

        // 3. Bottom Bento Row (Slideshow + 12 Tiles)
        LinearLayout botRow = new LinearLayout(this);
        botRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f);
        brLp.topMargin = 8;

        FrameLayout slideCard = buildSlideshowCard();
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.92f);
        botRow.addView(slideCard, slLp);

        LinearLayout tilesCard = buildTilesCard();
        LinearLayout.LayoutParams tlLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2.20f);
        tlLp.leftMargin = 8;
        botRow.addView(tilesCard, tlLp);

        root.addView(botRow, brLp);

        setContentView(root);
    }

    private LinearLayout buildStatusBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(4, 0, 4, 0);

        TextView brand = UiKit.label(this, "✨ GenieOS", 11, UiKit.C_BLUE_TXT, true);
        bar.addView(brand);

        sbCapclip = UiKit.pill(this, "📋 Capclip", 0x2A10B981, 0x6610B981, UiKit.C_GREEN_TXT, 10);
        sbCapclip.setOnClickListener(v -> {
            UiKit.flash(v);
            NativeModals.showCapclipDialog(this, this::fetchDashboard);
        });
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p1.leftMargin = 8;
        bar.addView(sbCapclip, p1);

        sbVpn = UiKit.pill(this, "🛡 VPN 关", 0x2294A3B8, 0x4494A3B8, UiKit.C_MUTED, 10);
        sbVpn.setOnClickListener(v -> {
            UiKit.flash(v);
            openPackage("com.github.metacubex.clash.meta", "Clash");
        });
        bar.addView(sbVpn, p1);

        // Spacer
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        sbCpu = UiKit.label(this, "⚡ --%", 10, UiKit.C_AMBER_TXT, true);
        sbNet = UiKit.label(this, "↓ 0K/s ↑ 0K/s", 10, 0xFF7DD3FC, false);
        sbWifi = UiKit.label(this, "📶 --", 10, UiKit.C_TEXT, false);
        sbBright = UiKit.label(this, "☀ --%", 10, UiKit.C_AMBER_TXT, false);
        sbVol = UiKit.label(this, "🔊 --%", 10, UiKit.C_GREEN_TXT, false);

        TextView sbSet = UiKit.pill(this, "⚙ 设置", 0x283B82F6, 0x5560A5FA, UiKit.C_TEXT, 10);
        sbSet.setOnClickListener(v -> {
            UiKit.flash(v);
            launchComponent("com.android.settings", "com.android.settings.Settings", "系统设置");
        });

        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.leftMargin = 10;
        bar.addView(sbCpu);
        bar.addView(sbNet, sp);
        bar.addView(sbWifi, sp);
        bar.addView(sbBright, sp);
        bar.addView(sbVol, sp);
        bar.addView(sbSet, sp);
        return bar;
    }

    private LinearLayout buildClockTelemetryCard() {
        LinearLayout card = UiKit.card(this, 12, 8);

        // Clock + Alarm pill
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        tvClock = UiKit.label(this, "00:00:00", 28, Color.WHITE, true);
        tvClock.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        top.addView(tvClock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvAlarmPill = UiKit.pill(this, "⏰ 闹钟", 0x33F59E0B, 0x77FBBF24, UiKit.C_AMBER_TXT, 11);
        tvAlarmPill.setOnClickListener(v -> {
            UiKit.flash(v);
            NativeModals.showAlarmDialog(this, this::fetchDashboard);
        });
        top.addView(tvAlarmPill);
        card.addView(top);

        // Date + Weather row
        LinearLayout dw = new LinearLayout(this);
        dw.setOrientation(LinearLayout.HORIZONTAL);
        dw.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dwLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dwLp.topMargin = 2;

        tvDate = UiKit.label(this, "加载中...", 11, UiKit.C_MUTED, false);
        dw.addView(tvDate, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvWeather = UiKit.pill(this, "🌤 天气加载中", 0x2A3B82F6, 0x5560A5FA, UiKit.C_BLUE_TXT, 11);
        tvWeather.setOnClickListener(v -> {
            UiKit.flash(v);
            NativeModals.showWeatherDialog(this, lastWeather);
        });
        dw.addView(tvWeather);
        card.addView(dw, dwLp);

        // Clickable News ticker
        tvNews = UiKit.label(this, "📰 热点新闻加载中...", 11, 0xFFE2E8F0, false);
        tvNews.setBackground(UiKit.roundRect(UiKit.C_CARD_INNER, 8, 1, 0x3360A5FA));
        tvNews.setPadding(8, 4, 8, 4);
        tvNews.setSingleLine(true);
        tvNews.setEllipsize(TextUtils.TruncateAt.END);
        tvNews.setOnClickListener(v -> {
            UiKit.flash(v);
            NativeModals.showNewsDialog(this, lastNews);
        });
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = 6;
        card.addView(tvNews, nLp);

        // 6 Telemetry Chips (2 rows x 3 cols)
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = 6;
        chipWifi = makeChip("📶 Wi-Fi --");
        chipBright = makeChip("☀ 亮度 --");
        chipUptime = makeChip("⏱ 运行 --");
        addChipRow(r1, chipWifi, chipBright, chipUptime);
        card.addView(r1, rLp);

        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = 4;
        chipKcal = makeChip("🔥 0 kcal");
        chipVoice = makeChip("🎙 声纹 0");
        chipChats = makeChip("💬 对话 0");
        addChipRow(r2, chipKcal, chipVoice, chipChats);
        card.addView(r2, r2Lp);

        // 3 Progress Bars: CPU / RAM / Disk
        View[] cpuBar = makeBarRow("CPU", 0xFFF59E0B);
        barCpuFill = cpuBar[1];
        barCpuVal = (TextView) cpuBar[2];
        card.addView(cpuBar[0], rLp);

        View[] ramBar = makeBarRow("RAM", 0xFF3B82F6);
        barRamFill = ramBar[1];
        barRamVal = (TextView) ramBar[2];
        card.addView(ramBar[0], r2Lp);

        View[] diskBar = makeBarRow("存储", 0xFF10B981);
        barDiskFill = diskBar[1];
        barDiskVal = (TextView) diskBar[2];
        card.addView(diskBar[0], r2Lp);

        // Volume quick row
        LinearLayout volRow = new LinearLayout(this);
        volRow.setOrientation(LinearLayout.HORIZONTAL);
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.topMargin = 6;

        volRow.addView(UiKit.label(this, "🔊 音量", 11, UiKit.C_MUTED, false));
        tvVolNum = UiKit.label(this, "50%", 11, Color.WHITE, true);
        LinearLayout.LayoutParams vnLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vnLp.leftMargin = 6;
        volRow.addView(tvVolNum, vnLp);

        TextView btnMinus = UiKit.button(this, "－", 0xFF1E293B, UiKit.C_BORDER, Color.WHITE, 12, () -> adjustVolume(-10));
        btnMinus.setPadding(16, 2, 16, 2);
        TextView btnPlus = UiKit.button(this, "＋", 0xFF1E293B, UiKit.C_BORDER, Color.WHITE, 12, () -> adjustVolume(10));
        btnPlus.setPadding(16, 2, 16, 2);
        LinearLayout.LayoutParams bpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bpLp.leftMargin = 6;
        volRow.addView(btnMinus);
        volRow.addView(btnPlus, bpLp);
        card.addView(volRow, vLp);

        return card;
    }

    private TextView makeChip(String text) {
        TextView tv = UiKit.label(this, text, 10, 0xFFCBD5E1, false);
        tv.setBackground(UiKit.roundRect(UiKit.C_CARD_INNER, 7, 1, 0x2894A3B8));
        tv.setPadding(6, 3, 6, 3);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setGravity(Gravity.CENTER);
        return tv;
    }

    private void addChipRow(LinearLayout row, TextView c1, TextView c2, TextView c3) {
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = 4;
        row.addView(c1, lp1);
        row.addView(c2, lp2);
        row.addView(c3, lp2);
    }

    private View[] makeBarRow(String label, int fillColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvL = UiKit.label(this, label, 10, UiKit.C_MUTED, true);
        row.addView(tvL, new LinearLayout.LayoutParams(34, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(UiKit.roundRect(0xFF1E293B, 4, 0, 0));
        View fill = new View(this);
        fill.setBackground(UiKit.roundRect(fillColor, 4, 0, 0));
        track.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.1f));
        View empty = new View(this);
        track.addView(empty, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 99.9f));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, 7, 1f);
        tLp.leftMargin = 4;
        tLp.rightMargin = 6;
        row.addView(track, tLp);

        TextView tvV = UiKit.label(this, "--", 10, UiKit.C_TEXT, false);
        tvV.setGravity(Gravity.END);
        row.addView(tvV, new LinearLayout.LayoutParams(78, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new View[]{row, fill, tvV};
    }

    private void setBarPercent(View fill, int pct) {
        if (fill == null || !(fill.getParent() instanceof LinearLayout)) return;
        LinearLayout track = (LinearLayout) fill.getParent();
        int clamped = Math.max(2, Math.min(100, pct));
        ((LinearLayout.LayoutParams) fill.getLayoutParams()).weight = clamped;
        ((LinearLayout.LayoutParams) track.getChildAt(1).getLayoutParams()).weight = Math.max(0.1f, 100 - clamped);
        track.requestLayout();
    }

    private LinearLayout buildAiChatCard() {
        LinearLayout card = UiKit.card(this, 12, 8);

        // Header + Model Badge
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(UiKit.label(this, "🤖 AI 助手", 13, Color.WHITE, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvModelBadge = UiKit.pill(this, "加载中", 0x2A3B82F6, 0x6660A5FA, UiKit.C_BLUE_TXT, 10);
        hd.addView(tvModelBadge);
        card.addView(hd);

        // Interception toggles
        LinearLayout togRow = new LinearLayout(this);
        togRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = 6;

        btnIntIn = UiKit.button(this, "🎙 拦截输入", 0xFF1E293B, UiKit.C_BORDER, UiKit.C_MUTED, 11, () -> toggleInterception(true));
        btnIntOut = UiKit.button(this, "🔇 拦截输出", 0xFF1E293B, UiKit.C_BORDER, UiKit.C_MUTED, 11, () -> toggleInterception(false));
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b2.leftMargin = 6;
        togRow.addView(btnIntIn, b1);
        togRow.addView(btnIntOut, b2);
        card.addView(togRow, tLp);

        // Scrollable chat list (latest highlighted, history faded)
        chatScroll = new ScrollView(this);
        chatScroll.setVerticalScrollBarEnabled(false);
        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatList.addView(UiKit.label(this, "等待语音指令...", 12, UiKit.C_MUTED, false));
        chatScroll.addView(chatList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        svLp.topMargin = 6;
        card.addView(chatScroll, svLp);

        return card;
    }

    private LinearLayout buildMediaMemoryCol() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Top: Compact Media Center
        LinearLayout mediaCard = UiKit.card(this, 10, 8);
        LinearLayout mhd = new LinearLayout(this);
        mhd.setOrientation(LinearLayout.HORIZONTAL);
        mhd.setGravity(Gravity.CENTER_VERTICAL);
        mhd.addView(UiKit.label(this, "🎵 媒体中心", 12, Color.WHITE, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvMediaState = UiKit.pill(this, "空闲", 0x283B82F6, 0x5560A5FA, UiKit.C_BLUE_TXT, 10);
        mhd.addView(tvMediaState);
        mediaCard.addView(mhd);

        tvMediaTitle = UiKit.label(this, "暂无正在播放的媒体", 13, Color.WHITE, true);
        tvMediaTitle.setSingleLine(true);
        tvMediaTitle.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        tvMediaTitle.setMarqueeRepeatLimit(-1);
        tvMediaTitle.setSelected(true);
        LinearLayout.LayoutParams mtLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mtLp.topMargin = 5;
        mediaCard.addView(tvMediaTitle, mtLp);

        tvMediaPkg = UiKit.label(this, "来源: 待机", 10, UiKit.C_MUTED, false);
        tvMediaPkg.setSingleLine(true);
        tvMediaPkg.setEllipsize(TextUtils.TruncateAt.END);
        mediaCard.addView(tvMediaPkg);

        LinearLayout ctrl = new LinearLayout(this);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = 8;

        TextView btnPrev = UiKit.button(this, "⏮", 0xFF1E293B, UiKit.C_BORDER, Color.WHITE, 14, () -> sendMediaKey("prev"));
        btnPlayPause = UiKit.button(this, "▶", 0xFFE11D48, 0xFFFB7185, Color.WHITE, 14, this::togglePlayPause);
        TextView btnNext = UiKit.button(this, "⏭", 0xFF1E293B, UiKit.C_BORDER, Color.WHITE, 14, () -> sendMediaKey("next"));

        LinearLayout.LayoutParams mb1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams mb2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f);
        mb2.leftMargin = 6;
        LinearLayout.LayoutParams mb3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mb3.leftMargin = 6;
        ctrl.addView(btnPrev, mb1);
        ctrl.addView(btnPlayPause, mb2);
        ctrl.addView(btnNext, mb3);
        mediaCard.addView(ctrl, cLp);

        col.addView(mediaCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Bottom: Long-term Memory Card
        LinearLayout memCard = UiKit.card(this, 10, 8);
        memCard.setOnClickListener(v -> {
            UiKit.flash(v);
            openConsole(UiKit.SERVER_BASE + "/");
        });
        LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        mcLp.topMargin = 8;

        LinearLayout memHd = new LinearLayout(this);
        memHd.setOrientation(LinearLayout.HORIZONTAL);
        memHd.setGravity(Gravity.CENTER_VERTICAL);
        memHd.addView(UiKit.label(this, "🧠 长期记忆速览", 12, Color.WHITE, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        memHd.addView(UiKit.pill(this, "USER.md", 0x2A10B981, 0x6610B981, UiKit.C_GREEN_TXT, 9));
        memCard.addView(memHd);

        memList = new LinearLayout(this);
        memList.setOrientation(LinearLayout.VERTICAL);
        memList.addView(UiKit.label(this, "加载记忆中...", 11, UiKit.C_MUTED, false));
        LinearLayout.LayoutParams mlLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        mlLp.topMargin = 5;
        memCard.addView(memList, mlLp);

        col.addView(memCard, mcLp);
        return col;
    }

    private FrameLayout buildSlideshowCard() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(UiKit.roundRect(UiKit.C_CARD, 16, 1, UiKit.C_BORDER));
        frame.setPadding(4, 4, 4, 4);

        ivSlide = new ImageView(this);
        ivSlide.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ivSlide.setBackgroundColor(0xFF0B1120);
        ivSlide.setOnClickListener(v -> NativeModals.showGalleryDialog(this, this::fetchGallery));
        frame.addView(ivSlide, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Zero-CPU privacy glass overlay
        slidePrivacyMask = new LinearLayout(this);
        slidePrivacyMask.setOrientation(LinearLayout.VERTICAL);
        slidePrivacyMask.setGravity(Gravity.CENTER);
        slidePrivacyMask.setBackgroundColor(0xF50B1120);
        slidePrivacyMask.addView(UiKit.label(this, "🌫", 24, UiKit.C_BLUE_TXT, false));
        slidePrivacyMask.addView(UiKit.label(this, "相册已遮挡（点眼睛恢复）", 11, UiKit.C_MUTED, false));
        slidePrivacyMask.setVisibility(slidePrivacy ? View.VISIBLE : View.GONE);
        slidePrivacyMask.setOnClickListener(v -> toggleSlidePrivacy());
        frame.addView(slidePrivacyMask, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top-right controls
        LinearLayout ctrls = new LinearLayout(this);
        ctrls.setOrientation(LinearLayout.HORIZONTAL);
        ctrls.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        cLp.topMargin = 6;
        cLp.rightMargin = 6;

        TextView bPrev = makeMiniSlideBtn("‹", () -> stepSlide(-1));
        btnSlidePause = makeMiniSlideBtn(slidePaused ? "▶" : "⏸", this::toggleSlidePause);
        btnSlidePrivacy = makeMiniSlideBtn(slidePrivacy ? "👁" : "🌫", this::toggleSlidePrivacy);
        TextView bNext = makeMiniSlideBtn("›", () -> stepSlide(1));

        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ml.leftMargin = 4;
        ctrls.addView(bPrev);
        ctrls.addView(btnSlidePause, ml);
        ctrls.addView(btnSlidePrivacy, ml);
        ctrls.addView(bNext, ml);
        frame.addView(ctrls, cLp);

        // Bottom-left badge
        tvSlideInfo = UiKit.pill(this, "🖼 相册", 0xAA0F172A, UiKit.C_BORDER, Color.WHITE, 10);
        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        bLp.bottomMargin = 6;
        bLp.leftMargin = 6;
        frame.addView(tvSlideInfo, bLp);

        return frame;
    }

    private TextView makeMiniSlideBtn(String text, Runnable onClick) {
        TextView tv = UiKit.label(this, text, 11, Color.WHITE, true);
        tv.setBackground(UiKit.roundRect(0xB80F172A, 14, 1, 0x6694A3B8));
        tv.setPadding(9, 3, 9, 3);
        tv.setOnClickListener(v -> {
            UiKit.flash(v);
            onClick.run();
        });
        return tv;
    }

    private LinearLayout buildTilesCard() {
        LinearLayout card = UiKit.card(this, 10, 8);
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(UiKit.label(this, "⚡ 快捷入口", 12, Color.WHITE, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hd.addView(UiKit.label(this, "长按磁贴可交换位置", 10, UiKit.C_MUTED, false));
        card.addView(hd);

        tileGridRoot = new LinearLayout(this);
        tileGridRoot.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        gLp.topMargin = 6;
        card.addView(tileGridRoot, gLp);

        renderTiles();
        return card;
    }

    private void renderTiles() {
        if (tileGridRoot == null) return;
        tileGridRoot.removeAllViews();
        int cols = 6;
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (r > 0) rLp.topMargin = 6;

            for (int c = 0; c < cols; c++) {
                int idx = r * cols + c;
                if (idx >= tileOrder.size()) break;
                final String id = tileOrder.get(idx);
                TileDef def = tileDefs.get(id);
                if (def == null) continue;

                boolean selected = id.equals(swapSelectedId);
                LinearLayout tile = new LinearLayout(this);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setGravity(Gravity.CENTER);
                tile.setBackground(UiKit.roundRect(
                        selected ? 0x55F59E0B : def.bg,
                        12,
                        selected ? 2 : 1,
                        selected ? 0xFFFBBF24 : def.border
                ));
                TextView tvIcon = UiKit.label(this, def.icon, 20, Color.WHITE, false);
                tvIcon.setGravity(Gravity.CENTER);
                tile.addView(tvIcon, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView tvL = UiKit.label(this, def.label, 11, UiKit.C_TEXT, true);
                tvL.setSingleLine(true);
                tvL.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lLp.topMargin = 2;
                tile.addView(tvL, lLp);

                tile.setOnClickListener(v -> {
                    UiKit.flash(v);
                    if (swapSelectedId != null) {
                        if (!swapSelectedId.equals(id)) {
                            int i1 = tileOrder.indexOf(swapSelectedId);
                            int i2 = tileOrder.indexOf(id);
                            if (i1 >= 0 && i2 >= 0) {
                                Collections.swap(tileOrder, i1, i2);
                                saveTileOrder();
                                UiKit.toast(this, "已交换磁贴位置");
                            }
                        }
                        swapSelectedId = null;
                        renderTiles();
                        return;
                    }
                    onTileClick(id);
                });

                tile.setOnLongClickListener(v -> {
                    swapSelectedId = id.equals(swapSelectedId) ? null : id;
                    renderTiles();
                    if (swapSelectedId != null) {
                        UiKit.toast(this, "已选中「" + def.label + "」，点击另一个磁贴即可互换");
                    }
                    return true;
                });

                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c > 0) tLp.leftMargin = 6;
                row.addView(tile, tLp);
            }
            tileGridRoot.addView(row, rLp);
        }
    }

    private void onTileClick(String id) {
        switch (id) {
            case "console":
                openConsole(UiKit.SERVER_BASE + "/");
                break;
            case "lxmusic":
                openPackage("cn.toside.music.mobile", "洛雪音乐");
                break;
            case "bili":
                openPackage("com.xx.blbl", "B站");
                break;
            case "youtube":
                openPackage("org.smarttube.stable", "YouTube");
                break;
            case "clash":
                openPackage("com.github.metacubex.clash.meta", "Clash");
                break;
            case "capclip":
                NativeModals.showCapclipDialog(this, this::fetchDashboard);
                break;
            case "camera":
                try {
                    JSONObject b = new JSONObject();
                    b.put("action", "photo");
                    UiKit.toast(this, "📷 正在拍照...");
                    UiKit.postJson("/api/speaker/control", b, (j, e) -> UiKit.MAIN.postDelayed(this::fetchGallery, 1200));
                } catch (Throwable ignored) {}
                break;
            case "gallery":
                NativeModals.showGalleryDialog(this, this::fetchGallery);
                break;
            case "voiceprint":
                openConsole(UiKit.SERVER_BASE + "/#voiceprint");
                break;
            case "stock_home":
                launchComponent("com.alibaba.ailabs.genie.launcher",
                        "com.alibaba.ailabs.genie.launcher.activity.AdultHomeActivity", "原厂桌面");
                break;
            case "all_apps":
                showAllAppsDialog();
                break;
            case "settings":
                launchComponent("com.android.settings", "com.android.settings.Settings", "系统设置");
                break;
        }
    }

    // ==================== Data Polling & Binding ====================

    private void fetchDashboard() {
        UiKit.getJson("/api/dashboard", (json, err) -> {
            if (json == null || !active) return;

            // 1. Metrics
            JSONObject m = json.optJSONObject("metrics");
            if (m != null && m.optBoolean("connected", false)) {
                int cpu = m.optInt("cpu_pct", 0);
                int ramPct = m.optInt("ram_pct", 0);
                int ramUsed = m.optInt("ram_used_mb", 0);
                int ramTotal = m.optInt("ram_total_mb", 972);
                String diskAvail = m.optString("disk_avail", "--");
                String diskPctStr = m.optString("disk_pct", "0%").replace("%", "").trim();
                int diskPct = 0;
                try { diskPct = Integer.parseInt(diskPctStr); } catch (Throwable ignored) {}
                int bright = m.optInt("brightness_pct", 50);
                currentVolPct = m.optInt("volume", currentVolPct);
                boolean vpn = m.optBoolean("vpn_active", false);

                sbCpu.setText("⚡ " + cpu + "%");
                sbBright.setText("☀ " + bright + "%");
                sbVol.setText("🔊 " + currentVolPct + "%");
                tvVolNum.setText(currentVolPct + "%");

                sbVpn.setText(vpn ? "🛡 VPN 开" : "🛡 VPN 关");
                sbVpn.setBackground(UiKit.roundRect(vpn ? 0x3310B981 : 0x2294A3B8, 24, 1, vpn ? 0x8834D399 : 0x4494A3B8));
                sbVpn.setTextColor(vpn ? UiKit.C_GREEN_TXT : UiKit.C_MUTED);

                JSONObject net = m.optJSONObject("net");
                if (net != null) {
                    sbNet.setText("↓ " + net.optString("rx_text", "0K/s") + " ↑ " + net.optString("tx_text", "0K/s"));
                }
                JSONObject wifi = m.optJSONObject("wifi");
                if (wifi != null) {
                    String ssid = wifi.optString("ssid", "");
                    String rssi = wifi.optString("rssi", "");
                    sbWifi.setText("📶 " + ssid + " " + rssi + "dBm");
                    chipWifi.setText("📶 " + rssi + "dBm");
                }

                chipBright.setText("☀ " + bright + "%");
                chipUptime.setText("⏱ " + m.optString("uptime", "--"));

                setBarPercent(barCpuFill, cpu);
                barCpuVal.setText(cpu + "%");
                setBarPercent(barRamFill, ramPct);
                barRamVal.setText(ramUsed + "/" + ramTotal + "M");
                setBarPercent(barDiskFill, diskPct);
                barDiskVal.setText("剩 " + diskAvail);

                JSONObject media = m.optJSONObject("media");
                if (media != null) {
                    if (System.currentTimeMillis() > mediaLockUntil) {
                        mediaPlaying = media.optBoolean("playing", false);
                        updateMediaButtonUi();
                    }
                    String title = media.optString("title", "暂无正在播放的媒体");
                    String pkg = media.optString("package", "");
                    if (!title.equals(tvMediaTitle.getText().toString())) {
                        tvMediaTitle.setText(title);
                    }
                    tvMediaPkg.setText("来源: " + (pkg.isEmpty() ? "待机" : pkg));
                }
            }

            // 2. Weather & News
            JSONObject w = json.optJSONObject("weather");
            if (w != null && w.optBoolean("ok", false)) {
                lastWeather = w;
                tvWeather.setText(w.optString("icon", "🌤") + " " + w.optString("city", "") + " " + w.optString("temp", "--") + "°C");
            }
            JSONArray news = json.optJSONArray("news");
            if (news != null && news.length() > 0) {
                lastNews = news;
                if (tvNews.getText().toString().contains("加载中")) {
                    rotateNews();
                }
            }

            // 3. Telemetry chips (diet, voiceprint, chats)
            JSONObject diet = json.optJSONObject("today_diet");
            chipKcal.setText("🔥 " + (diet != null ? diet.optInt("kcal", 0) : 0) + " kcal");
            chipVoice.setText("🎙 声纹 " + json.optInt("voiceprints_count", 0));
            chipChats.setText("💬 对话 " + json.optInt("today_chat_count", 0));

            // 4. Capclip & Alarms pills
            JSONObject cc = json.optJSONObject("capclip");
            if (cc != null) {
                boolean conn = cc.optBoolean("connected", false);
                sbCapclip.setText(conn ? "📋 Capclip ●" : "📋 Capclip ○");
                sbCapclip.setTextColor(conn ? UiKit.C_GREEN_TXT : UiKit.C_AMBER_TXT);
            }
            JSONObject al = json.optJSONObject("alarms");
            if (al != null) {
                int cnt = al.optInt("active_count", 0);
                if (!al.isNull("next_timer_sec")) {
                    tvAlarmPill.setText("⏱ " + al.optInt("next_timer_sec") + "s");
                } else {
                    tvAlarmPill.setText(cnt > 0 ? ("⏰ 闹钟 " + cnt) : "⏰ 闹钟");
                }
            }

            // 5. Model & Interception
            JSONObject am = json.optJSONObject("active_model");
            if (am != null) {
                String nm = am.optString("name", "");
                if (nm.isEmpty()) nm = am.optString("model", "AI");
                tvModelBadge.setText(nm);
            }
            JSONObject inter = json.optJSONObject("interception");
            if (inter != null) {
                interceptInput = inter.optBoolean("intercept_input", false);
                interceptOutput = inter.optBoolean("intercept_output", false);
                LocalControlServer.interceptOutputEnabled = interceptOutput;
                updateInterceptionUi();
            }

            // 6. Recent Chats
            JSONArray chats = json.optJSONArray("recent_chats");
            if (chats != null) {
                renderChats(chats);
            }

            // 7. Memory notes
            JSONArray mems = json.optJSONArray("memory_notes");
            if (mems != null) {
                memList.removeAllViews();
                if (mems.length() == 0) {
                    memList.addView(UiKit.label(this, "暂无长期记忆", 11, UiKit.C_MUTED, false));
                } else {
                    int start = Math.max(0, mems.length() - 3);
                    for (int i = mems.length() - 1; i >= start; i--) {
                        TextView tv = UiKit.label(this, "· " + mems.optString(i), 11, 0xFFCBD5E1, false);
                        tv.setSingleLine(true);
                        tv.setEllipsize(TextUtils.TruncateAt.END);
                        tv.setBackground(UiKit.roundRect(UiKit.C_CARD_INNER, 6, 0, 0));
                        tv.setPadding(6, 3, 6, 3);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        lp.topMargin = 3;
                        memList.addView(tv, lp);
                    }
                }
            }
        });
    }

    private void renderChats(JSONArray chats) {
        int len = chats.length();
        String sig = len + ":" + (len > 0 ? chats.optJSONObject(len - 1).optLong("id", 0) : 0);
        if (sig.equals(lastChatSig)) return;
        lastChatSig = sig;

        chatList.removeAllViews();
        liveSubtitleView = null;
        if (len == 0) {
            chatList.addView(UiKit.label(this, "暂无对话，喊「天猫精灵」开始吧", 12, UiKit.C_MUTED, false));
            return;
        }
        int start = Math.max(0, len - 8);
        for (int i = start; i < len; i++) {
            JSONObject c = chats.optJSONObject(i);
            if (c == null) continue;
            boolean isLatest = (i == len - 1);

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(UiKit.roundRect(
                    isLatest ? 0x3A2563EB : UiKit.C_CARD_INNER,
                    10,
                    1,
                    isLatest ? 0xAA60A5FA : 0x2694A3B8
            ));
            box.setPadding(9, 6, 9, 6);
            box.setAlpha(isLatest ? 1.0f : 0.52f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > start) lp.topMargin = 5;

            LinearLayout uRow = new LinearLayout(this);
            uRow.setOrientation(LinearLayout.HORIZONTAL);
            TextView tvU = UiKit.label(this, "🗣 " + c.optString("user"), 11, isLatest ? Color.WHITE : UiKit.C_TEXT, true);
            tvU.setSingleLine(true);
            tvU.setEllipsize(TextUtils.TruncateAt.END);
            uRow.addView(tvU, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            uRow.addView(UiKit.label(this, c.optString("ts"), 9, UiKit.C_MUTED, false));
            box.addView(uRow);

            TextView tvA = UiKit.label(this, c.optString("assistant"), 11, isLatest ? UiKit.C_BLUE_TXT : 0xFFCBD5E1, false);
            tvA.setMaxLines(isLatest ? 3 : 2);
            tvA.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.topMargin = 2;
            box.addView(tvA, aLp);

            if (isLatest) liveSubtitleView = tvA;
            chatList.addView(box, lp);
        }
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void rotateNews() {
        if (lastNews == null || lastNews.length() == 0 || tvNews == null) return;
        JSONObject n = lastNews.optJSONObject(newsIndex % lastNews.length());
        newsIndex = (newsIndex + 1) % lastNews.length();
        if (n != null) {
            tvNews.setText("📰 " + n.optString("title"));
        }
    }

    private void fetchGallery() {
        UiKit.getJson("/api/gallery", (json, err) -> {
            if (json == null || !active) return;
            JSONArray arr = json.optJSONArray("items");
            galleryItems.clear();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject it = arr.optJSONObject(i);
                    if (it != null) galleryItems.add(it);
                }
            }
            if (slideIndex >= galleryItems.size()) slideIndex = 0;
            renderSlide();
        });
    }

    private void renderSlide() {
        if (galleryItems.isEmpty()) {
            tvSlideInfo.setText("🖼 相册为空");
            return;
        }
        JSONObject it = galleryItems.get(slideIndex % galleryItems.size());
        tvSlideInfo.setText("🖼 相册 " + (slideIndex + 1) + "/" + galleryItems.size());
        if (!slidePrivacy) {
            UiKit.loadBitmap(it.optString("url"), 340, bmp -> {
                if (ivSlide != null && bmp != null) ivSlide.setImageBitmap(bmp);
            });
        }
    }

    private void stepSlide(int delta) {
        if (galleryItems.isEmpty()) return;
        slideIndex = (slideIndex + delta + galleryItems.size()) % galleryItems.size();
        renderSlide();
    }

    private void toggleSlidePause() {
        slidePaused = !slidePaused;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SLIDE_PAUSED, slidePaused).apply();
        btnSlidePause.setText(slidePaused ? "▶" : "⏸");
        UiKit.toast(this, slidePaused ? "相册轮播已暂停" : "相册轮播已恢复");
    }

    private void toggleSlidePrivacy() {
        slidePrivacy = !slidePrivacy;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SLIDE_PRIVACY, slidePrivacy).apply();
        slidePrivacyMask.setVisibility(slidePrivacy ? View.VISIBLE : View.GONE);
        btnSlidePrivacy.setText(slidePrivacy ? "👁" : "🌫");
        if (!slidePrivacy) renderSlide();
    }

    // ==================== Controls ====================

    private void adjustVolume(int delta) {
        currentVolPct = Math.max(0, Math.min(100, currentVolPct + delta));
        tvVolNum.setText(currentVolPct + "%");
        sbVol.setText("🔊 " + currentVolPct + "%");
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(currentVolPct * max / 100f), 0);
            }
            JSONObject b = new JSONObject();
            b.put("action", "volume");
            b.put("value", String.valueOf(currentVolPct));
            UiKit.postJson("/api/speaker/control", b, null);
        } catch (Throwable ignored) {}
    }

    private void toggleInterception(boolean isInput) {
        if (isInput) interceptInput = !interceptInput;
        else interceptOutput = !interceptOutput;
        updateInterceptionUi();
        try {
            JSONObject b = new JSONObject();
            b.put("intercept_input", interceptInput);
            b.put("intercept_output", interceptOutput);
            UiKit.postJson("/api/interception", b, null);
        } catch (Throwable ignored) {}
    }

    private void updateInterceptionUi() {
        btnIntIn.setBackground(UiKit.roundRect(interceptInput ? 0xFF2563EB : 0xFF1E293B, 10, 1, interceptInput ? 0xFF60A5FA : UiKit.C_BORDER));
        btnIntIn.setTextColor(interceptInput ? Color.WHITE : UiKit.C_MUTED);
        btnIntOut.setBackground(UiKit.roundRect(interceptOutput ? 0xFF2563EB : 0xFF1E293B, 10, 1, interceptOutput ? 0xFF60A5FA : UiKit.C_BORDER));
        btnIntOut.setTextColor(interceptOutput ? Color.WHITE : UiKit.C_MUTED);
    }

    private void togglePlayPause() {
        mediaPlaying = !mediaPlaying;
        mediaLockUntil = System.currentTimeMillis() + 5000;
        updateMediaButtonUi();
        sendMediaKey(mediaPlaying ? "play" : "pause");
    }

    private void updateMediaButtonUi() {
        tvMediaState.setText(mediaPlaying ? "播放中" : "空闲");
        tvMediaState.setTextColor(mediaPlaying ? UiKit.C_GREEN_TXT : UiKit.C_BLUE_TXT);
        btnPlayPause.setText(mediaPlaying ? "⏸" : "▶");
        btnPlayPause.setBackground(UiKit.roundRect(mediaPlaying ? 0xFFFB7185 : 0xFFE11D48, 10, 1, 0xFFFDA4AF));
    }

    private void sendMediaKey(String key) {
        try {
            JSONObject b = new JSONObject();
            b.put("key", key);
            UiKit.postJson("/api/media/control", b, null);
        } catch (Throwable ignored) {}
    }

    // ==================== App Launchers ====================

    private void openConsole(String url) {
        Intent i = new Intent(this, ConsoleWebActivity.class);
        i.putExtra("url", url);
        startActivity(i);
    }

    private void openPackage(String pkg, String label) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } else {
                UiKit.toast(this, "未安装 " + label);
            }
        } catch (Throwable e) {
            UiKit.toast(this, "打开失败: " + label);
        }
    }

    private void launchComponent(String pkg, String cls, String label) {
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(pkg, cls));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable e) {
            UiKit.toast(this, "无法打开 " + label);
        }
    }

    private void showAllAppsDialog() {
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN, null);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        Collections.sort(apps, new Comparator<ResolveInfo>() {
            @Override
            public int compare(ResolveInfo a, ResolveInfo b) {
                return a.loadLabel(pm).toString().compareToIgnoreCase(b.loadLabel(pm).toString());
            }
        });

        List<String> labels = new ArrayList<>();
        final List<ResolveInfo> filtered = new ArrayList<>();
        for (ResolveInfo ri : apps) {
            if (ri.activityInfo.packageName.equals(getPackageName())) continue;
            labels.add(ri.loadLabel(pm).toString() + " (" + ri.activityInfo.packageName + ")");
            filtered.add(ri);
        }

        new AlertDialog.Builder(this)
                .setTitle("全部应用")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    ResolveInfo ri = filtered.get(which);
                    launchComponent(ri.activityInfo.packageName, ri.activityInfo.name, ri.loadLabel(pm).toString());
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    // ==================== Lifecycle ====================

    private void hideSystemUI() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        );
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeInstance = this;
        active = true;
        hideSystemUI();
        UiKit.MAIN.removeCallbacks(clockTick);
        UiKit.MAIN.removeCallbacks(dashboardPoll);
        UiKit.MAIN.removeCallbacks(newsTick);
        UiKit.MAIN.removeCallbacks(slideTick);
        UiKit.MAIN.removeCallbacks(galleryPoll);
        UiKit.MAIN.post(clockTick);
        UiKit.MAIN.post(dashboardPoll);
        UiKit.MAIN.postDelayed(newsTick, 6000);
        UiKit.MAIN.post(galleryPoll);
        UiKit.MAIN.postDelayed(slideTick, 5000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        active = false;
        UiKit.MAIN.removeCallbacks(clockTick);
        UiKit.MAIN.removeCallbacks(dashboardPoll);
        UiKit.MAIN.removeCallbacks(newsTick);
        UiKit.MAIN.removeCallbacks(slideTick);
        UiKit.MAIN.removeCallbacks(galleryPoll);
    }

    public static void updateSubtitle(final String text) {
        final MainActivity inst = activeInstance;
        if (inst != null && text != null && !text.isEmpty()) {
            UiKit.MAIN.post(() -> {
                if (inst.liveSubtitleView != null) {
                    inst.liveSubtitleView.setText(text);
                }
            });
        }
    }

    @Override
    public void onBackPressed() {
        if (swapSelectedId != null) {
            swapSelectedId = null;
            renderTiles();
        }
    }
}
