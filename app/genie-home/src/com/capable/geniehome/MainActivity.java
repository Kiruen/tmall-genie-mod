package com.capable.geniehome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public class MainActivity extends Activity {

    private static final String DASHBOARD_URL = "http://192.168.0.168:8765/dashboard";
    private WebView webView;
    private static MainActivity activeInstance;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LocalControlServer.start(this);
        RtspServerService.ensureStarted(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUI();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#060A14"));

        webView = new WebView(this);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        webView.setBackgroundColor(Color.parseColor("#060A14"));
        webView.addJavascriptInterface(new NativeBridge(), "GenieNative");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                view.postDelayed(() -> view.loadUrl(DASHBOARD_URL), 3000);
            }
        });
        webView.loadUrl(DASHBOARD_URL);

        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    public class NativeBridge {
        @JavascriptInterface
        public void openConsole(final String url) {
            runOnUiThread(() -> {
                Intent i = new Intent(MainActivity.this, ConsoleWebActivity.class);
                i.putExtra("url", url);
                startActivity(i);
            });
        }

        @JavascriptInterface
        public void copyText(final String text) {
            runOnUiThread(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("Capclip", text == null ? "" : text));
                        Toast.makeText(MainActivity.this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "复制失败", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void openPackage(final String pkg) {
            runOnUiThread(() -> {
                try {
                    Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                    if (i != null) {
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                    } else {
                        Toast.makeText(MainActivity.this, "应用未安装: " + pkg, Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "打开失败: " + pkg, Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void runAction(final String action) {
            runOnUiThread(() -> {
                if ("netease".equals(action)) {
                    openNetEaseMusic();
                } else if ("stock_home".equals(action)) {
                    launchComponent("com.alibaba.ailabs.genie.launcher",
                            "com.alibaba.ailabs.genie.launcher.activity.AdultHomeActivity", "原厂桌面");
                } else if ("settings".equals(action)) {
                    launchComponent("com.android.settings", "com.android.settings.Settings", "系统设置");
                } else if ("all_apps".equals(action)) {
                    showAllAppsDialog();
                }
            });
        }
    }

    private void openNetEaseMusic() {
        String[] pkgs = new String[]{
                "com.netease.cloudmusic",
                "com.netease.cloudmusic.iot",
                "com.netease.cloudmusic.lite",
                "com.netease.cloudmusic.car"
        };
        PackageManager pm = getPackageManager();
        for (String pkg : pkgs) {
            Intent intent = pm.getLaunchIntentForPackage(pkg);
            if (intent != null) {
                startActivity(intent);
                return;
            }
        }
        Toast.makeText(this, "尚未安装网易云音乐", Toast.LENGTH_SHORT).show();
    }

    private void launchComponent(String pkg, String cls, String label) {
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(pkg, cls));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开 " + label, Toast.LENGTH_SHORT).show();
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
        hideSystemUI();
    }

    public static void updateSubtitle(final String text) {
        final MainActivity inst = activeInstance;
        if (inst != null && inst.webView != null && text != null && !text.isEmpty()) {
            final String safe = text.replace("'", "\\'").replace("\n", " ");
            inst.runOnUiThread(() -> inst.webView.evaluateJavascript(
                    "if(document.getElementById('cpA'))document.getElementById('cpA').textContent='" + safe + "';",
                    null));
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null) {
            webView.evaluateJavascript("if(typeof closeModal==='function')closeModal();", null);
        }
    }
}
