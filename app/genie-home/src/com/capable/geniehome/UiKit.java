package com.capable.geniehome;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Zero-dependency pure native Android UI, async HTTP JSON & Bitmap cache kit.
 * Replaces heavy Chromium WebView (~140MB RAM) with 60fps native RenderThread views (~15MB RAM).
 */
public final class UiKit {
    public static final String SERVER_BASE = "http://192.168.0.168:8765";

    public static final int C_BG = 0xFF070B14;
    public static final int C_CARD = 0xEB101828;
    public static final int C_CARD_INNER = 0xB80B1120;
    public static final int C_BORDER = 0x3894A3B8;
    public static final int C_TEXT = 0xFFF1F5F9;
    public static final int C_MUTED = 0xFF94A3B8;
    public static final int C_BLUE = 0xFF3B82F6;
    public static final int C_BLUE_TXT = 0xFF93C5FD;
    public static final int C_GREEN = 0xFF10B981;
    public static final int C_GREEN_TXT = 0xFF6EE7B7;
    public static final int C_AMBER = 0xFFF59E0B;
    public static final int C_AMBER_TXT = 0xFFFDE68A;
    public static final int C_ROSE = 0xFFF43F5E;

    public static final Handler MAIN = new Handler(Looper.getMainLooper());
    public static final ExecutorService NET = Executors.newFixedThreadPool(3);

    private static final LruCache<String, Bitmap> BMP_CACHE = new LruCache<String, Bitmap>(8 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };

    public interface JsonCallback {
        void onResult(JSONObject json, String err);
    }

    public interface BitmapCallback {
        void onBitmap(Bitmap bmp);
    }

    public static GradientDrawable roundRect(int fillColor, int radiusPx, int strokeWidth, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(radiusPx);
        if (strokeWidth > 0) {
            d.setStroke(strokeWidth, strokeColor);
        }
        return d;
    }

    public static GradientDrawable gradRect(int startColor, int endColor, int radiusPx) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{startColor, endColor});
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static TextView label(Context ctx, String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    public static TextView pill(Context ctx, String text, int bg, int border, int txtColor, float sp) {
        TextView tv = label(ctx, text, sp, txtColor, true);
        tv.setBackground(roundRect(bg, 24, 1, border));
        tv.setPadding(12, 3, 12, 3);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        return tv;
    }

    public static TextView button(Context ctx, String text, int bg, int border, int txtColor, float sp, Runnable onClick) {
        TextView tv = label(ctx, text, sp, txtColor, true);
        tv.setBackground(roundRect(bg, 10, 1, border));
        tv.setPadding(14, 7, 14, 7);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(v -> {
            flash(v);
            if (onClick != null) onClick.run();
        });
        return tv;
    }

    public static LinearLayout card(Context ctx, int padH, int padV) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setBackground(roundRect(C_CARD, 16, 1, C_BORDER));
        ll.setPadding(padH, padV, padH, padV);
        return ll;
    }

    public static void flash(View v) {
        v.setAlpha(0.55f);
        v.postDelayed(() -> v.setAlpha(1f), 110);
    }

    public static void toast(Context ctx, String msg) {
        MAIN.post(() -> Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show());
    }

    public static void copyToClipboard(Context ctx, String text) {
        MAIN.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Capclip", text == null ? "" : text));
                    Toast.makeText(ctx, "已复制到音箱剪贴板", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable ignored) {}
        });
    }

    public static void getJson(String path, JsonCallback cb) {
        requestJson("GET", path, null, cb);
    }

    public static void postJson(String path, JSONObject body, JsonCallback cb) {
        requestJson("POST", path, body == null ? "{}" : body.toString(), cb);
    }

    public static void deleteJson(String path, JsonCallback cb) {
        requestJson("DELETE", path, null, cb);
    }

    private static void requestJson(String method, String path, String body, JsonCallback cb) {
        NET.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(path.startsWith("http") ? path : (SERVER_BASE + path));
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod(method);
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(6000);
                conn.setUseCaches(false);
                if (body != null) {
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    byte[] bytes = body.getBytes("UTF-8");
                    OutputStream os = conn.getOutputStream();
                    os.write(bytes);
                    os.flush();
                    os.close();
                }
                int code = conn.getResponseCode();
                InputStream is = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                if (is != null) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
                    is.close();
                }
                String raw = baos.toString("UTF-8");
                JSONObject obj = raw.trim().startsWith("{") ? new JSONObject(raw) : new JSONObject();
                if (cb != null) MAIN.post(() -> cb.onResult(obj, null));
            } catch (Throwable t) {
                if (cb != null) MAIN.post(() -> cb.onResult(null, t.getMessage()));
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    public static void loadBitmap(String path, int maxW, BitmapCallback cb) {
        String fullUrl = path.startsWith("http") ? path : (SERVER_BASE + path);
        String key = fullUrl + "@" + maxW;
        Bitmap cached = BMP_CACHE.get(key);
        if (cached != null && !cached.isRecycled()) {
            MAIN.post(() -> cb.onBitmap(cached));
            return;
        }
        NET.execute(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(fullUrl).openConnection();
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(6000);
                InputStream is = conn.getInputStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
                is.close();
                byte[] data = baos.toByteArray();

                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, opts);
                int sample = 1;
                while (opts.outWidth / sample > maxW * 2) sample *= 2;
                opts.inJustDecodeBounds = false;
                opts.inSampleSize = sample;
                opts.inPreferredConfig = Bitmap.Config.RGB_565; // Half the RAM!
                Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
                if (bmp != null) {
                    BMP_CACHE.put(key, bmp);
                    MAIN.post(() -> cb.onBitmap(bmp));
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }
}
