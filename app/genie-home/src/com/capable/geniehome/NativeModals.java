package com.capable.geniehome;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure native Android dialogs for Weather, News, Alarms/Timers, Capclip Sync, and Gallery.
 * Opens in < 5ms with zero WebView overhead.
 */
public final class NativeModals {

    private static Dialog createBaseDialog(Activity act, String title, String actionText, Runnable actionFn, LinearLayout[] bodyHolder) {
        Dialog dlg = new Dialog(act);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(UiKit.roundRect(0xFF0F172A, 18, 2, 0x7760A5FA));
        root.setPadding(18, 14, 18, 14);

        // Header
        LinearLayout hd = new LinearLayout(act);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = UiKit.label(act, title, 16, Color.WHITE, true);
        hd.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (actionText != null && actionFn != null) {
            TextView btnAct = UiKit.button(act, actionText, 0xFF2563EB, 0xFF60A5FA, Color.WHITE, 12, actionFn);
            LinearLayout.LayoutParams lpA = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lpA.rightMargin = 8;
            hd.addView(btnAct, lpA);
        }
        TextView btnClose = UiKit.button(act, "✕ 关闭", 0xFF1E293B, UiKit.C_BORDER, UiKit.C_TEXT, 12, dlg::dismiss);
        hd.addView(btnClose);
        root.addView(hd);

        View div = new View(act);
        div.setBackgroundColor(UiKit.C_BORDER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        dlp.topMargin = 10;
        dlp.bottomMargin = 10;
        root.addView(div, dlp);

        ScrollView sv = new ScrollView(act);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        bodyHolder[0] = body;
        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = 860;
            lp.height = 490;
            w.setAttributes(lp);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        dlg.show();
        return dlg;
    }

    private static void speak(Activity act, String text) {
        try {
            JSONObject body = new JSONObject();
            body.put("action", "speak");
            body.put("value", text);
            UiKit.postJson("/api/speaker/control", body, null);
            UiKit.toast(act, "正在播报...");
        } catch (Throwable ignored) {}
    }

    // 1. Weather 3-day Forecast
    public static void showWeatherDialog(Activity act, JSONObject w) {
        if (w == null || !w.optBoolean("ok", false)) {
            UiKit.toast(act, "天气尚未加载");
            return;
        }
        String city = w.optString("city", "本地");
        String speakTxt = city + "当前" + w.optString("desc", "") + "，气温" + w.optString("temp", "") + "度，体感" + w.optString("feels", "") + "度，今天" + w.optString("min", "") + "到" + w.optString("max", "") + "度，湿度百分之" + w.optString("humidity", "") + "。";

        LinearLayout[] holder = new LinearLayout[1];
        createBaseDialog(act, "🌤 " + city + " 天气详情与3天预报", "🔊 播报天气", () -> speak(act, speakTxt), holder);
        LinearLayout body = holder[0];

        // Current banner
        LinearLayout cur = new LinearLayout(act);
        cur.setOrientation(LinearLayout.VERTICAL);
        cur.setBackground(UiKit.roundRect(0x333B82F6, 12, 1, 0x6660A5FA));
        cur.setPadding(14, 10, 14, 10);
        cur.addView(UiKit.label(act, w.optString("icon", "🌤") + "  " + city + " " + w.optString("temp", "--") + "°C · " + w.optString("desc", ""), 18, Color.WHITE, true));
        cur.addView(UiKit.label(act, "体感 " + w.optString("feels", "--") + "°C · 湿度 " + w.optString("humidity", "--") + "% · 风速 " + w.optString("wind_kmph", "--") + " km/h · 紫外线 " + w.optString("uv", "--"), 12, UiKit.C_BLUE_TXT, false));
        body.addView(cur);

        JSONArray fc = w.optJSONArray("forecast");
        if (fc != null) {
            for (int i = 0; i < fc.length(); i++) {
                JSONObject d = fc.optJSONObject(i);
                if (d == null) continue;
                LinearLayout card = new LinearLayout(act);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(UiKit.roundRect(0x881E293B, 12, 1, UiKit.C_BORDER));
                card.setPadding(12, 8, 12, 8);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.topMargin = 10;

                LinearLayout dhd = new LinearLayout(act);
                dhd.setOrientation(LinearLayout.HORIZONTAL);
                dhd.addView(UiKit.label(act, "📅 " + d.optString("date"), 13, Color.WHITE, true),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                dhd.addView(UiKit.label(act, d.optString("min") + "°C ~ " + d.optString("max") + "°C · 日出 " + d.optString("sunrise") + " / 日落 " + d.optString("sunset"), 12, UiKit.C_AMBER_TXT, true));
                card.addView(dhd);

                JSONArray hrs = d.optJSONArray("hourly");
                if (hrs != null && hrs.length() > 0) {
                    LinearLayout row = new LinearLayout(act);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.topMargin = 6;
                    for (int j = 0; j < hrs.length(); j++) {
                        JSONObject h = hrs.optJSONObject(j);
                        if (h == null) continue;
                        LinearLayout cell = new LinearLayout(act);
                        cell.setOrientation(LinearLayout.VERTICAL);
                        cell.setGravity(Gravity.CENTER);
                        cell.setBackground(UiKit.roundRect(0xCC0F172A, 8, 1, UiKit.C_BORDER));
                        cell.setPadding(4, 5, 4, 5);
                        cell.addView(UiKit.label(act, h.optString("time"), 10, UiKit.C_MUTED, false));
                        cell.addView(UiKit.label(act, h.optString("temp") + "°", 14, UiKit.C_BLUE_TXT, true));
                        TextView desc = UiKit.label(act, h.optString("desc"), 9, UiKit.C_TEXT, false);
                        desc.setSingleLine(true);
                        desc.setEllipsize(TextUtils.TruncateAt.END);
                        cell.addView(desc);
                        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        if (j > 0) hlp.leftMargin = 5;
                        row.addView(cell, hlp);
                    }
                    card.addView(row, rlp);
                }
                body.addView(card, clp);
            }
        }
    }

    // 2. Hot News Dialog
    public static void showNewsDialog(Activity act, JSONArray news) {
        if (news == null || news.length() == 0) {
            UiKit.toast(act, "新闻加载中");
            return;
        }
        JSONObject first = news.optJSONObject(0);
        String firstSpeak = first != null ? (first.optString("title") + "。" + first.optString("abstract")) : "";

        LinearLayout[] holder = new LinearLayout[1];
        createBaseDialog(act, "📰 实时热点新闻", "🔊 朗读头条", () -> speak(act, firstSpeak), holder);
        LinearLayout body = holder[0];

        for (int i = 0; i < news.length(); i++) {
            JSONObject n = news.optJSONObject(i);
            if (n == null) continue;
            final String title = n.optString("title");
            final String abs = n.optString("abstract");
            LinearLayout card = new LinearLayout(act);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiKit.roundRect(0x991E293B, 10, 1, UiKit.C_BORDER));
            card.setPadding(12, 9, 12, 9);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) clp.topMargin = 8;

            LinearLayout hd = new LinearLayout(act);
            hd.setOrientation(LinearLayout.HORIZONTAL);
            hd.setGravity(Gravity.CENTER_VERTICAL);
            TextView tvT = UiKit.label(act, (i + 1) + ". " + title, 14, Color.WHITE, true);
            hd.addView(tvT, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            hd.addView(UiKit.button(act, "🔊 朗读", 0x333B82F6, 0x6660A5FA, UiKit.C_BLUE_TXT, 11, () -> speak(act, title + "。" + abs)));
            card.addView(hd);

            TextView tvA = UiKit.label(act, abs, 12, 0xFFCBD5E1, false);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = 4;
            card.addView(tvA, alp);

            TextView tvM = UiKit.label(act, n.optString("source") + "  " + n.optString("time"), 10, UiKit.C_MUTED, false);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = 4;
            card.addView(tvM, mlp);
            body.addView(card, clp);
        }
    }

    // 3. Alarm / Memo Reminder / Timer Dialog
    public static void showAlarmDialog(Activity act, Runnable onChanged) {
        LinearLayout[] holder = new LinearLayout[1];
        final Runnable[] reloadRef = new Runnable[1];
        createBaseDialog(act, "⏰ 闹钟 · 备忘提醒 · 计时器", "🔄 刷新", () -> { if (reloadRef[0] != null) reloadRef[0].run(); }, holder);
        LinearLayout body = holder[0];

        // Quick countdown presets
        LinearLayout presets = new LinearLayout(act);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        presets.setGravity(Gravity.CENTER_VERTICAL);
        presets.addView(UiKit.label(act, "快捷计时：", 12, UiKit.C_MUTED, false));
        int[] secs = new int[]{60, 180, 300, 600, 900, 1800};
        for (int s : secs) {
            TextView btn = UiKit.button(act, "⏱ " + (s / 60) + "分", 0xFF1E293B, UiKit.C_BORDER, UiKit.C_AMBER_TXT, 12, () -> {
                try {
                    JSONObject b = new JSONObject();
                    b.put("kind", "timer");
                    b.put("duration_sec", s);
                    b.put("note", (s / 60) + "分钟计时");
                    UiKit.postJson("/api/alarms", b, (j, e) -> {
                        UiKit.toast(act, "已开启 " + (s / 60) + " 分钟倒计时");
                        if (onChanged != null) onChanged.run();
                        if (reloadRef[0] != null) reloadRef[0].run();
                    });
                } catch (Throwable ignored) {}
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = 6;
            presets.addView(btn, lp);
        }
        body.addView(presets);

        // Add alarm row
        LinearLayout addRow = new LinearLayout(act);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arlp.topMargin = 10;

        EditText etTime = new EditText(act);
        etTime.setText("07:30");
        etTime.setHint("HH:MM");
        etTime.setTextColor(Color.WHITE);
        etTime.setHintTextColor(UiKit.C_MUTED);
        etTime.setTextSize(13);
        etTime.setBackground(UiKit.roundRect(0xCC0B1120, 8, 1, UiKit.C_BORDER));
        etTime.setPadding(12, 8, 12, 8);
        addRow.addView(etTime, new LinearLayout.LayoutParams(100, ViewGroup.LayoutParams.WRAP_CONTENT));

        EditText etNote = new EditText(act);
        etNote.setHint("备忘/提醒内容（到点语音播报）");
        etNote.setTextColor(Color.WHITE);
        etNote.setHintTextColor(UiKit.C_MUTED);
        etNote.setTextSize(13);
        etNote.setBackground(UiKit.roundRect(0xCC0B1120, 8, 1, UiKit.C_BORDER));
        etNote.setPadding(12, 8, 12, 8);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nlp.leftMargin = 8;
        nlp.rightMargin = 8;
        addRow.addView(etNote, nlp);

        addRow.addView(UiKit.button(act, "＋ 添加闹钟", 0xFF2563EB, 0xFF60A5FA, Color.WHITE, 12, () -> {
            String hm = etTime.getText().toString().trim();
            String note = etNote.getText().toString().trim();
            if (hm.isEmpty()) hm = "08:00";
            if (note.isEmpty()) note = "闹钟时间到了";
            try {
                JSONObject b = new JSONObject();
                b.put("kind", "alarm");
                b.put("time", hm);
                b.put("repeat", "once");
                b.put("note", note);
                UiKit.postJson("/api/alarms", b, (j, e) -> {
                    etNote.setText("");
                    UiKit.toast(act, "闹钟已添加");
                    if (onChanged != null) onChanged.run();
                    if (reloadRef[0] != null) reloadRef[0].run();
                });
            } catch (Throwable ignored) {}
        }));
        body.addView(addRow, arlp);

        LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = 10;
        body.addView(listBox, llp);

        reloadRef[0] = () -> {
            listBox.removeAllViews();
            listBox.addView(UiKit.label(act, "加载中...", 12, UiKit.C_MUTED, false));
            UiKit.getJson("/api/alarms", (json, err) -> {
                listBox.removeAllViews();
                JSONArray items = json != null ? json.optJSONArray("items") : null;
                if (items == null || items.length() == 0) {
                    listBox.addView(UiKit.label(act, "暂无闹钟/提醒/计时，可直接喊「天猫精灵，下午三点提醒我退货」", 12, UiKit.C_MUTED, false));
                    return;
                }
                for (int i = items.length() - 1; i >= 0; i--) {
                    JSONObject it = items.optJSONObject(i);
                    if (it == null) continue;
                    final String id = it.optString("id");
                    String kind = it.optString("kind");
                    boolean en = it.optBoolean("enabled", true);
                    String tag = "timer".equals(kind) ? ("⏱ 剩余 " + it.optInt("remaining_sec") + " 秒")
                            : ("reminder".equals(kind) ? ("📌 " + it.optString("run_at")) : ("⏰ " + it.optString("time")));

                    LinearLayout row = new LinearLayout(act);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setBackground(UiKit.roundRect(0x991E293B, 10, 1, UiKit.C_BORDER));
                    row.setPadding(12, 8, 12, 8);
                    row.setAlpha(en ? 1f : 0.5f);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.topMargin = 6;

                    LinearLayout info = new LinearLayout(act);
                    info.setOrientation(LinearLayout.VERTICAL);
                    info.addView(UiKit.label(act, tag, 14, UiKit.C_AMBER_TXT, true));
                    info.addView(UiKit.label(act, "📝 " + it.optString("note"), 12, UiKit.C_TEXT, false));
                    row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView btnTog = UiKit.button(act, en ? "已开" : "已关", 0xFF1E293B, UiKit.C_BORDER, Color.WHITE, 11, () ->
                            UiKit.postJson("/api/alarms/" + id + "/toggle", null, (j, e) -> {
                                if (onChanged != null) onChanged.run();
                                reloadRef[0].run();
                            }));
                    row.addView(btnTog);

                    TextView btnDel = UiKit.button(act, "删", 0x44F43F5E, 0x88F43F5E, 0xFFFDA4AF, 11, () ->
                            UiKit.deleteJson("/api/alarms/" + id, (j, e) -> {
                                if (onChanged != null) onChanged.run();
                                reloadRef[0].run();
                            }));
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    dlp.leftMargin = 6;
                    row.addView(btnDel, dlp);
                    listBox.addView(row, rlp);
                }
            });
        };
        reloadRef[0].run();
    }

    // 4. Capclip Cross-Device Sync Dialog
    public static void showCapclipDialog(Activity act, Runnable onChanged) {
        LinearLayout[] holder = new LinearLayout[1];
        final Runnable[] reloadRef = new Runnable[1];
        createBaseDialog(act, "📋 Capclip 跨端同步", "🔄 刷新", () -> { if (reloadRef[0] != null) reloadRef[0].run(); }, holder);
        LinearLayout body = holder[0];

        // Status banner + controls
        LinearLayout banner = new LinearLayout(act);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(UiKit.roundRect(0x2A10B981, 10, 1, 0x6610B981));
        banner.setPadding(12, 8, 12, 8);
        TextView tvStatus = UiKit.label(act, "📋 Capclip 精简版 · 连接检查中...", 13, UiKit.C_GREEN_TXT, true);
        banner.addView(tvStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final boolean[] enabledState = new boolean[]{true};
        TextView btnToggle = UiKit.button(act, "⏸ 暂停", 0xFF1E293B, UiKit.C_BORDER, Color.WHITE, 11, () -> {
            try {
                JSONObject b = new JSONObject();
                b.put("enabled", !enabledState[0]);
                UiKit.postJson("/api/capclip/config", b, (j, e) -> {
                    UiKit.toast(act, !enabledState[0] ? "Capclip 已开启" : "Capclip 已暂停");
                    if (onChanged != null) onChanged.run();
                    UiKit.MAIN.postDelayed(reloadRef[0], 600);
                });
            } catch (Throwable ignored) {}
        });
        banner.addView(btnToggle);
        TextView btnPhoto = UiKit.button(act, "📷 发最新照片", 0xFF1E293B, UiKit.C_BORDER, Color.WHITE, 11, () -> {
            try {
                JSONObject b = new JSONObject();
                b.put("mode", "latest_photo");
                UiKit.toast(act, "正在上传最新照片...");
                UiKit.postJson("/api/capclip/send", b, (j, e) -> {
                    boolean ok = j != null && j.optBoolean("ok", false);
                    UiKit.toast(act, ok ? "照片已发送到同步组" : "发送失败");
                    UiKit.MAIN.postDelayed(reloadRef[0], 600);
                });
            } catch (Throwable ignored) {}
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = 6;
        banner.addView(btnPhoto, plp);
        body.addView(banner);

        // Send text row
        LinearLayout sendRow = new LinearLayout(act);
        sendRow.setOrientation(LinearLayout.HORIZONTAL);
        sendRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = 10;
        EditText etSend = new EditText(act);
        etSend.setHint("输入文字发送到同步组...");
        etSend.setTextColor(Color.WHITE);
        etSend.setHintTextColor(UiKit.C_MUTED);
        etSend.setTextSize(13);
        etSend.setBackground(UiKit.roundRect(0xCC0B1120, 8, 1, UiKit.C_BORDER));
        etSend.setPadding(12, 8, 12, 8);
        sendRow.addView(etSend, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView btnSend = UiKit.button(act, "发送文字", 0xFF10B981, 0xFF34D399, 0xFF022C22, 12, () -> {
            String txt = etSend.getText().toString().trim();
            if (txt.isEmpty()) return;
            try {
                JSONObject b = new JSONObject();
                b.put("mode", "text");
                b.put("text", txt);
                b.put("kind", "clip");
                UiKit.postJson("/api/capclip/send", b, (j, e) -> {
                    etSend.setText("");
                    UiKit.toast(act, "已发送到同步组");
                    UiKit.MAIN.postDelayed(reloadRef[0], 500);
                });
            } catch (Throwable ignored) {}
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = 8;
        sendRow.addView(btnSend, slp);
        body.addView(sendRow, srlp);

        LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = 10;
        body.addView(listBox, llp);

        reloadRef[0] = () -> {
            listBox.removeAllViews();
            listBox.addView(UiKit.label(act, "加载同步记录中...", 12, UiKit.C_MUTED, false));
            UiKit.getJson("/api/capclip", (json, err) -> {
                listBox.removeAllViews();
                if (json == null) {
                    listBox.addView(UiKit.label(act, "无法连接 GenieAI 服务端", 12, 0xFFFDA4AF, false));
                    return;
                }
                JSONObject st = json.optJSONObject("status");
                if (st != null) {
                    enabledState[0] = st.optBoolean("enabled", true);
                    boolean conn = st.optBoolean("connected", false);
                    String grp = st.optString("group_id", "default");
                    tvStatus.setText("📋 Capclip · " + (conn ? ("已连接 · " + grp) : (enabledState[0] ? "重连中..." : "已暂停")) + " (" + st.optString("server_url") + ")");
                    btnToggle.setText(enabledState[0] ? "⏸ 暂停" : "▶ 开启");
                }
                JSONArray hist = json.optJSONArray("history");
                if (hist == null || hist.length() == 0) {
                    listBox.addView(UiKit.label(act, "暂无同步记录，在手机 Capclip 发一条文字或图片试试", 12, UiKit.C_MUTED, false));
                    return;
                }
                for (int i = 0; i < hist.length(); i++) {
                    JSONObject it = hist.optJSONObject(i);
                    if (it == null) continue;
                    final String txt = it.optString("text");
                    String imgUrl = it.optString("image_url");

                    LinearLayout card = new LinearLayout(act);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setBackground(UiKit.roundRect(0x991E293B, 10, 1, UiKit.C_BORDER));
                    card.setPadding(12, 8, 12, 8);
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) clp.topMargin = 6;

                    LinearLayout meta = new LinearLayout(act);
                    meta.setOrientation(LinearLayout.HORIZONTAL);
                    meta.setGravity(Gravity.CENTER_VERTICAL);
                    meta.addView(UiKit.label(act, "[" + it.optString("kind") + "] " + it.optString("from") + " · " + it.optString("ts"), 11, UiKit.C_MUTED, false),
                            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    meta.addView(UiKit.button(act, "📋 复制", 0x2A10B981, 0x6610B981, UiKit.C_GREEN_TXT, 11, () -> UiKit.copyToClipboard(act, txt)));
                    TextView btnSpk = UiKit.button(act, "🔊 朗读", 0x2A3B82F6, 0x6660A5FA, UiKit.C_BLUE_TXT, 11, () -> speak(act, txt));
                    LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    spLp.leftMargin = 6;
                    meta.addView(btnSpk, spLp);
                    card.addView(meta);

                    TextView tvBody = UiKit.label(act, txt, 13, Color.WHITE, false);
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    blp.topMargin = 4;
                    card.addView(tvBody, blp);

                    if (!imgUrl.isEmpty()) {
                        ImageView iv = new ImageView(act);
                        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(220, 140);
                        ilp.topMargin = 6;
                        card.addView(iv, ilp);
                        UiKit.loadBitmap(imgUrl, 240, iv::setImageBitmap);
                    }

                    // Long press menu
                    card.setOnLongClickListener(v -> {
                        showCapclipItemMenu(act, txt, reloadRef[0]);
                        return true;
                    });
                    listBox.addView(card, clp);
                }
            });
        };
        reloadRef[0].run();
    }

    private static void showCapclipItemMenu(Activity act, String txt, Runnable onReload) {
        LinearLayout[] holder = new LinearLayout[1];
        final Dialog[] dlgRef = new Dialog[1];
        dlgRef[0] = createBaseDialog(act, "📋 条目操作菜单", null, null, holder);
        LinearLayout body = holder[0];
        body.addView(UiKit.label(act, txt, 13, UiKit.C_TEXT, false));
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = 16;
        TextView b1 = UiKit.button(act, "📋 复制内容", 0xFF059669, 0xFF34D399, Color.WHITE, 13, () -> {
            UiKit.copyToClipboard(act, txt);
            dlgRef[0].dismiss();
        });
        TextView b2 = UiKit.button(act, "🔊 语音朗读", 0xFF2563EB, 0xFF60A5FA, Color.WHITE, 13, () -> {
            speak(act, txt);
            dlgRef[0].dismiss();
        });
        TextView b3 = UiKit.button(act, "📤 重发到同步组", 0xFF1E293B, UiKit.C_BORDER, Color.WHITE, 13, () -> {
            try {
                JSONObject b = new JSONObject();
                b.put("mode", "text");
                b.put("text", txt);
                b.put("kind", "clip");
                UiKit.postJson("/api/capclip/send", b, (j, e) -> {
                    UiKit.toast(act, "已重发到同步组");
                    if (onReload != null) onReload.run();
                });
            } catch (Throwable ignored) {}
            dlgRef[0].dismiss();
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(b1, blp);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp2.leftMargin = 10;
        row.addView(b2, blp2);
        row.addView(b3, blp2);
        body.addView(row, rlp);
    }

    // 5. Native Gallery Dialog
    public static void showGalleryDialog(Activity act, Runnable onChanged) {
        LinearLayout[] holder = new LinearLayout[1];
        final Runnable[] reloadRef = new Runnable[1];
        createBaseDialog(act, "🖼 音箱相册", "📷 拍一张", () -> {
            try {
                JSONObject b = new JSONObject();
                b.put("action", "photo");
                UiKit.toast(act, "拍照中...");
                UiKit.postJson("/api/speaker/control", b, (j, e) -> {
                    if (onChanged != null) onChanged.run();
                    UiKit.MAIN.postDelayed(reloadRef[0], 1200);
                });
            } catch (Throwable ignored) {}
        }, holder);
        LinearLayout body = holder[0];

        reloadRef[0] = () -> {
            body.removeAllViews();
            body.addView(UiKit.label(act, "加载相册中...", 12, UiKit.C_MUTED, false));
            UiKit.getJson("/api/gallery", (json, err) -> {
                body.removeAllViews();
                JSONArray items = json != null ? json.optJSONArray("items") : null;
                if (items == null || items.length() == 0) {
                    body.addView(UiKit.label(act, "相册为空，点右上角「📷 拍一张」或用 Capclip 发照片", 13, UiKit.C_MUTED, false));
                    return;
                }
                int cols = 4;
                for (int i = 0; i < items.length(); i += cols) {
                    LinearLayout row = new LinearLayout(act);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) rlp.topMargin = 10;
                    for (int c = 0; c < cols; c++) {
                        int idx = i + c;
                        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        if (c > 0) clp.leftMargin = 8;
                        if (idx >= items.length()) {
                            row.addView(new View(act), clp);
                            continue;
                        }
                        JSONObject it = items.optJSONObject(idx);
                        final String url = it.optString("url");
                        final String name = it.optString("name");

                        LinearLayout cell = new LinearLayout(act);
                        cell.setOrientation(LinearLayout.VERTICAL);
                        cell.setBackground(UiKit.roundRect(0xAA1E293B, 10, 1, UiKit.C_BORDER));
                        cell.setPadding(6, 6, 6, 6);

                        ImageView iv = new ImageView(act);
                        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        iv.setBackgroundColor(0xFF0B1120);
                        iv.setOnClickListener(v -> showFullImage(act, url, it.optString("ts")));
                        cell.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 115));
                        UiKit.loadBitmap(url, 220, iv::setImageBitmap);

                        LinearLayout ft = new LinearLayout(act);
                        ft.setOrientation(LinearLayout.HORIZONTAL);
                        ft.setGravity(Gravity.CENTER_VERTICAL);
                        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        flp.topMargin = 4;
                        ft.addView(UiKit.label(act, it.optString("ts"), 10, UiKit.C_MUTED, false),
                                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        TextView del = UiKit.label(act, "删", 11, 0xFFFDA4AF, true);
                        del.setPadding(8, 2, 4, 2);
                        del.setOnClickListener(v -> UiKit.deleteJson("/api/gallery/" + name, (j, e) -> {
                            if (onChanged != null) onChanged.run();
                            reloadRef[0].run();
                        }));
                        ft.addView(del);
                        cell.addView(ft, flp);
                        row.addView(cell, clp);
                    }
                    body.addView(row, rlp);
                }
            });
        };
        reloadRef[0].run();
    }

    private static void showFullImage(Activity act, String url, String ts) {
        LinearLayout[] holder = new LinearLayout[1];
        createBaseDialog(act, "🖼 查看大图 · " + ts, null, null, holder);
        ImageView iv = new ImageView(act);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        holder[0].addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 410));
        UiKit.loadBitmap(url, 800, iv::setImageBitmap);
    }
}
