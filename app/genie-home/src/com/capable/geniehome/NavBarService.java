package com.capable.geniehome;

import android.accessibilityservice.AccessibilityService;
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

public class NavBarService extends AccessibilityService {
    private WindowManager wm;
    private LinearLayout barRoot;
    private TextView miniBtn;
    private boolean collapsed = false;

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
        barRoot.setBackgroundColor(Color.argb(218, 9, 13, 24));
        barRoot.setPadding(12, 0, 12, 0);

        TextView btnClash = new TextView(this);
        btnClash.setText("🛡");
        btnClash.setTextColor(Color.argb(220, 96, 165, 250));
        btnClash.setTextSize(16);
        btnClash.setGravity(Gravity.CENTER);
        btnClash.setOnClickListener(v -> {
            v.setAlpha(0.45f);
            v.postDelayed(() -> v.setAlpha(1f), 140);
            openClash();
        });
        barRoot.addView(btnClash, new LinearLayout.LayoutParams(52, LinearLayout.LayoutParams.MATCH_PARENT));

        TextView btnBack = makeNavButton("◁", 22, () -> performGlobalAction(GLOBAL_ACTION_BACK));
        TextView btnHome = makeNavButton("○", 23, this::goGenieHome);
        TextView btnRecents = makeNavButton("▢", 21, () -> performGlobalAction(GLOBAL_ACTION_RECENTS));

        LinearLayout.LayoutParams lpCenter = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        barRoot.addView(btnBack, lpCenter);
        barRoot.addView(btnHome, lpCenter);
        barRoot.addView(btnRecents, lpCenter);

        TextView btnHide = new TextView(this);
        btnHide.setText("⌄");
        btnHide.setTextColor(Color.argb(180, 148, 163, 184));
        btnHide.setTextSize(16);
        btnHide.setGravity(Gravity.CENTER);
        btnHide.setPadding(12, 0, 12, 0);
        btnHide.setOnClickListener(v -> {
            collapsed = true;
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
        miniBtn.setOnClickListener(v -> {
            collapsed = false;
            showNavBar();
        });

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

    private TextView makeNavButton(String symbol, float sp, Runnable action) {
        TextView tv = new TextView(this);
        tv.setText(symbol);
        tv.setTextColor(Color.argb(235, 241, 245, 249));
        tv.setTextSize(sp);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(v -> {
            v.setAlpha(0.45f);
            v.postDelayed(() -> v.setAlpha(1f), 140);
            try { action.run(); } catch (Throwable ignored) {}
        });
        return tv;
    }

    private void openClash() {
        try {
            Intent it = getPackageManager().getLaunchIntentForPackage("com.github.metacubex.clash.meta");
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

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        removeViews();
        super.onDestroy();
    }
}
