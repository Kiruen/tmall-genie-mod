package com.capable.geniehome;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class NavBarService extends AccessibilityService {
    private WindowManager wm;
    private LinearLayout barRoot;
    private TextView miniBtn;
    private LinearLayout taskPanel;

    private static final String[][] QUICK_APPS = new String[][]{
            {"🏠 极简桌面", "com.capable.geniehome"},
            {"🛡 Clash", "com.github.metacubex.clash.meta"},
            {"🎧 洛雪音乐", "cn.toside.music.mobile"},
            {"📺 B站", "com.xx.blbl"},
            {"▶ YouTube", "org.smarttube.stable"},
            {"🎵 网易云", "com.netease.cloudmusic"},
            {"🎬 抖音", "com.ss.android.ugc.aweme"},
            {"⚙ 系统设置", "com.android.settings"}
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        showNavBar();
    }

    private int overlayType() {
        if (Build.VERSION.SDK_INT >= 26) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        }
        return WindowManager.LayoutParams.TYPE_PHONE;
    }

    private void showNavBar() {
        removeViews();
        if (wm == null) return;

        barRoot = new LinearLayout(this);
        barRoot.setOrientation(LinearLayout.HORIZONTAL);
        barRoot.setGravity(Gravity.CENTER);
        barRoot.setBackgroundColor(Color.argb(228, 8, 12, 22));
        barRoot.setPadding(12, 0, 12, 0);

        TextView btnClash = new TextView(this);
        btnClash.setText("🛡");
        btnClash.setTextColor(Color.argb(225, 96, 165, 250));
        btnClash.setTextSize(16);
        btnClash.setGravity(Gravity.CENTER);
        btnClash.setOnClickListener(v -> {
            flash(v);
            hideTaskPanel();
            openApp("com.github.metacubex.clash.meta");
        });
        barRoot.addView(btnClash, new LinearLayout.LayoutParams(52, LinearLayout.LayoutParams.MATCH_PARENT));

        TextView btnBack = makeNavButton("◁", 22, () -> {
            if (taskPanel != null) {
                hideTaskPanel();
            } else {
                performGlobalAction(GLOBAL_ACTION_BACK);
            }
        });
        TextView btnHome = makeNavButton("○", 23, () -> {
            hideTaskPanel();
            goGenieHome();
        });
        TextView btnRecents = makeNavButton("▢", 21, this::toggleTaskPanel);

        LinearLayout.LayoutParams lpCenter = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        barRoot.addView(btnBack, lpCenter);
        barRoot.addView(btnHome, lpCenter);
        barRoot.addView(btnRecents, lpCenter);

        TextView btnHide = new TextView(this);
        btnHide.setText("⌄");
        btnHide.setTextColor(Color.argb(180, 148, 163, 184));
        btnHide.setTextSize(16);
        btnHide.setGravity(Gravity.CENTER);
        btnHide.setOnClickListener(v -> {
            hideTaskPanel();
            showMiniPill();
        });
        barRoot.addView(btnHide, new LinearLayout.LayoutParams(52, LinearLayout.LayoutParams.MATCH_PARENT));

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                36,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        try {
            wm.addView(barRoot, params);
        } catch (Throwable ignored) {}
    }

    private void toggleTaskPanel() {
        if (taskPanel != null) {
            hideTaskPanel();
            return;
        }
        if (wm == null) return;

        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        long availMb = 0, totalMb = 985;
        if (am != null) {
            am.getMemoryInfo(mi);
            availMb = mi.availMem / (1024 * 1024);
            totalMb = mi.totalMem / (1024 * 1024);
        }

        taskPanel = new LinearLayout(this);
        taskPanel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(242, 13, 20, 36));
        bg.setCornerRadius(20f);
        bg.setStroke(2, Color.argb(150, 96, 165, 250));
        taskPanel.setBackground(bg);
        taskPanel.setPadding(20, 16, 20, 16);

        // Header row
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("📋 任务管理器 · 可用内存 " + availMb + "MB / " + totalMb + "MB");
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        hd.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClean = makeChip("🧹 清理后台", Color.argb(220, 16, 185, 129), Color.WHITE, () -> {
            if (am != null) {
                for (String[] app : QUICK_APPS) {
                    if (!"com.capable.geniehome".equals(app[1]) && !"com.github.metacubex.clash.meta".equals(app[1])) {
                        try { am.killBackgroundProcesses(app[1]); } catch (Throwable ignored) {}
                    }
                }
            }
            Toast.makeText(this, "已清理后台应用内存", Toast.LENGTH_SHORT).show();
            hideTaskPanel();
        });
        hd.addView(btnClean);

        TextView btnClose = makeChip("✕ 关闭", Color.argb(200, 51, 65, 85), Color.WHITE, this::hideTaskPanel);
        LinearLayout.LayoutParams lpClose = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpClose.leftMargin = 10;
        hd.addView(btnClose, lpClose);
        taskPanel.addView(hd);

        // 2 rows x 4 columns quick switcher grid
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = 12;
            for (int c = 0; c < 4; c++) {
                int idx = r * 4 + c;
                final String label = QUICK_APPS[idx][0];
                final String pkg = QUICK_APPS[idx][1];
                TextView btn = makeChip(label, Color.argb(220, 30, 41, 59), Color.argb(245, 241, 245, 249), () -> {
                    hideTaskPanel();
                    if ("com.capable.geniehome".equals(pkg)) {
                        goGenieHome();
                    } else {
                        openApp(pkg);
                    }
                });
                btn.setPadding(8, 16, 8, 16);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) blp.leftMargin = 10;
                row.addView(btn, blp);
            }
            taskPanel.addView(row, rlp);
        }

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                760,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        params.y = 48;
        try {
            wm.addView(taskPanel, params);
        } catch (Throwable ignored) {}
    }

    private TextView makeChip(String text, int bgColor, int txtColor, Runnable action) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(txtColor);
        tv.setTextSize(14);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(16, 10, 16, 10);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bgColor);
        d.setCornerRadius(12f);
        d.setStroke(1, Color.argb(90, 148, 163, 184));
        tv.setBackground(d);
        tv.setOnClickListener(v -> {
            flash(v);
            try { action.run(); } catch (Throwable ignored) {}
        });
        return tv;
    }

    private void hideTaskPanel() {
        if (wm != null && taskPanel != null) {
            try { wm.removeView(taskPanel); } catch (Throwable ignored) {}
            taskPanel = null;
        }
    }

    private void showMiniPill() {
        removeViews();
        if (wm == null) return;

        miniBtn = new TextView(this);
        miniBtn.setText("⌃");
        miniBtn.setTextColor(Color.argb(220, 226, 232, 240));
        miniBtn.setTextSize(15);
        miniBtn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(190, 15, 23, 42));
        bg.setCornerRadius(14f);
        bg.setStroke(1, Color.argb(110, 148, 163, 184));
        miniBtn.setBackground(bg);
        miniBtn.setOnClickListener(v -> showNavBar());

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                46,
                26,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.BOTTOM | Gravity.END;
        params.x = 12;
        params.y = 4;
        try {
            wm.addView(miniBtn, params);
        } catch (Throwable ignored) {}
    }

    private void flash(View v) {
        v.setAlpha(0.45f);
        v.postDelayed(() -> v.setAlpha(1f), 140);
    }

    private TextView makeNavButton(String symbol, float sp, Runnable action) {
        TextView tv = new TextView(this);
        tv.setText(symbol);
        tv.setTextColor(Color.argb(235, 241, 245, 249));
        tv.setTextSize(sp);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(v -> {
            flash(v);
            try { action.run(); } catch (Throwable ignored) {}
        });
        return tv;
    }

    private void openApp(String pkg) {
        try {
            Intent it = getPackageManager().getLaunchIntentForPackage(pkg);
            if (it != null) {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(it);
            }
        } catch (Throwable ignored) {}
    }

    private void goGenieHome() {
        Intent it = new Intent(this, MainActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(it);
    }

    private void removeViews() {
        hideTaskPanel();
        if (wm == null) return;
        if (barRoot != null) {
            try { wm.removeView(barRoot); } catch (Throwable ignored) {}
            barRoot = null;
        }
        if (miniBtn != null) {
            try { wm.removeView(miniBtn); } catch (Throwable ignored) {}
            miniBtn = null;
        }
    }

    private long lastWaftKillMs = 0;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        String pkgName = pkg.toString();
        // 0ms on-device kill of Tmall Genie's white full-screen stock reply card (WaftTplActivity)
        if ("com.alibaba.genie.waft".equals(pkgName) && LocalControlServer.shouldSuppressWaft()) {
            long now = System.currentTimeMillis();
            if (now - lastWaftKillMs > 250) {
                lastWaftKillMs = now;
                try { performGlobalAction(GLOBAL_ACTION_BACK); } catch (Throwable ignored) {}
                goGenieHome();
            }
        }
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        removeViews();
        super.onDestroy();
    }
}
