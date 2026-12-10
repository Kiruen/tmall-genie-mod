package com.capable.geniehome;

import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

public class LocalControlServer {

    private static volatile boolean running = false;
    private static ServerSocket serverSocket;
    public static volatile boolean interceptOutputEnabled = true;
    public static volatile long suppressWaftUntil = 0;
    public static volatile int lastNonZeroVol = 40;

    public static boolean shouldSuppressWaft() {
        // Only suppress Waft white reply card during an active post-ASR interception window, never during wakeup/listening!
        return System.currentTimeMillis() < suppressWaftUntil;
    }

    public static synchronized void start(final Context ctx) {
        if (running) return;
        running = true;
        final Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(8766);
                while (running) {
                    Socket s = serverSocket.accept();
                    new Thread(() -> handle(appCtx, s)).start();
                }
            } catch (Exception ignored) {
                running = false;
            }
        }).start();
    }

    private static void handle(Context ctx, Socket s) {
        try {
            s.setSoTimeout(3000);
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String reqLine = br.readLine();
            if (reqLine == null) return;
            String[] parts = reqLine.split(" ");
            String pathAndQuery = parts.length >= 2 ? parts[1] : "/";
            Uri uri = Uri.parse("http://localhost" + pathAndQuery);
            String path = uri.getPath();

            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            String respJson = "{\"ok\":true}";

            if ("/ping".equals(path)) {
                int vol = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : 60;
                int max = am != null ? am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 100;
                respJson = "{\"ok\":true,\"volume\":" + vol + ",\"max\":" + max + "}";
            } else if ("/volume".equals(path) && am != null) {
                String v = uri.getQueryParameter("set");
                if (v != null) {
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    int target = Math.max(0, Math.min(max, Integer.parseInt(v)));
                    if (target > 0) {
                        lastNonZeroVol = target;
                        try { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0); } catch (Throwable ignored) {}
                    }
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                }
                int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                respJson = "{\"ok\":true,\"volume\":" + cur + ",\"max\":" + max + "}";
            } else if ("/mute_stock".equals(path)) {
                // 0ms synchronous stock TTS mute with on-device 4.5s auto-release failsafe
                suppressWaftUntil = System.currentTimeMillis() + 8000L;
                if (am != null) {
                    int curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    if (curVol > 0) lastNonZeroVol = curVol;
                    AudioCommandReceiver.grabExclusiveFocus(am);
                    try { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0); } catch (Throwable ignored) {}
                    try { am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0); } catch (Throwable ignored) {}
                }
                Intent home = new Intent(ctx, MainActivity.class);
                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                ctx.startActivity(home);
            } else if ("/unmute_stock".equals(path)) {
                suppressWaftUntil = 0;
                if (am != null) {
                    try { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0); } catch (Throwable ignored) {}
                    String v = uri.getQueryParameter("vol");
                    if (v != null) {
                        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                        int target = Math.max(0, Math.min(max, Integer.parseInt(v)));
                        if (target > 0) lastNonZeroVol = target;
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                    }
                    AudioCommandReceiver.releaseFocus(am);
                }
            } else if ("/play".equals(path)) {
                String url = uri.getQueryParameter("url");
                String sub = uri.getQueryParameter("subtitle");
                String vol = uri.getQueryParameter("volume");
                if (am != null) {
                    AudioCommandReceiver.releaseFocus(am);
                    try { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0); } catch (Throwable ignored) {}
                    if (vol != null) {
                        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                        int target = Math.max(0, Math.min(max, Integer.parseInt(vol)));
                        if (target > 0) lastNonZeroVol = target;
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                    }
                }
                Intent i = new Intent(ctx, AudioCommandReceiver.class);
                i.setAction("com.capable.geniehome.PLAY_AUDIO");
                i.putExtra("url", url);
                i.putExtra("subtitle", sub != null ? sub : "");
                ctx.sendBroadcast(i);
            } else if ("/stop".equals(path)) {
                Intent i = new Intent(ctx, AudioCommandReceiver.class);
                i.setAction("com.capable.geniehome.STOP_AUDIO");
                ctx.sendBroadcast(i);
            } else if ("/home".equals(path)) {
                Intent home = new Intent(ctx, MainActivity.class);
                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                ctx.startActivity(home);
            }

            byte[] body = respJson.getBytes("UTF-8");
            String hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                    + body.length + "\r\nConnection: close\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(hdr.getBytes("UTF-8"));
            os.write(body);
            os.flush();
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }
}
