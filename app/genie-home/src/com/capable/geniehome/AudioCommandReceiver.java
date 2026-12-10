package com.capable.geniehome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class AudioCommandReceiver extends BroadcastReceiver {

    private static MediaPlayer player;
    private static final AudioManager.OnAudioFocusChangeListener focusListener = focusChange -> {};
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static Runnable autoReleaseTask;

    public static void grabExclusiveFocus(AudioManager am) {
        if (am == null) return;
        try {
            // Use AUDIOFOCUS_GAIN_TRANSIENT (NOT EXCLUSIVE!) so smartapp's voice ASR mic is NEVER blocked!
            am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
        } catch (Throwable ignored) {}
        if (autoReleaseTask != null) mainHandler.removeCallbacks(autoReleaseTask);
        // On-device failsafe: always release focus + unmute within 4.5s even if PC server disconnects
        autoReleaseTask = () -> {
            try { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0); } catch (Throwable ignored) {}
            try {
                if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 && LocalControlServer.lastNonZeroVol > 0) {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, LocalControlServer.lastNonZeroVol, 0);
                }
            } catch (Throwable ignored) {}
            releaseFocus(am);
        };
        mainHandler.postDelayed(autoReleaseTask, 4500);
    }

    public static void releaseFocus(AudioManager am) {
        if (autoReleaseTask != null) {
            mainHandler.removeCallbacks(autoReleaseTask);
            autoReleaseTask = null;
        }
        if (am == null) return;
        try {
            am.abandonAudioFocus(focusListener);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;

        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);

        if ("android.intent.action.BOOT_COMPLETED".equals(action)) {
            RtspServerService.ensureStarted(context);
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                Intent home = new Intent(context, MainActivity.class);
                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(home);
            }, 6000);
            return;
        }

        if ("com.capable.geniehome.GRAB_FOCUS".equals(action)) {
            grabExclusiveFocus(am);
            return;
        }

        if ("com.capable.geniehome.RECORD_WAV".equals(action)) {
            final String uploadUrl = intent.getStringExtra("upload_url");
            final int durationMs = intent.getIntExtra("duration_ms", 3500);
            if (uploadUrl != null && !uploadUrl.isEmpty()) {
                new Thread(() -> recordAndUploadWav(uploadUrl, durationMs)).start();
            }
            return;
        }

        if ("com.capable.geniehome.STOP_AUDIO".equals(action)) {
            stopPlayer(am);
            MainActivity.updateSubtitle("");
            return;
        }

        if ("com.capable.geniehome.PLAY_AUDIO".equals(action)) {
            String url = intent.getStringExtra("url");
            String subtitle = intent.getStringExtra("subtitle");
            if (subtitle != null) {
                MainActivity.updateSubtitle(subtitle);
            }
            if (url == null || url.isEmpty()) return;

            stopPlayer(am);
            if (am != null) {
                am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }

            try {
                MediaPlayer mp = new MediaPlayer();
                mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
                mp.setDataSource(url);
                mp.setOnPreparedListener(MediaPlayer::start);
                mp.setOnCompletionListener(m -> {
                    stopPlayer(am);
                    new Handler(Looper.getMainLooper()).postDelayed(() -> MainActivity.updateSubtitle(""), 5000);
                });
                mp.setOnErrorListener((m, what, extra) -> {
                    stopPlayer(am);
                    return true;
                });
                mp.prepareAsync();
                player = mp;
            } catch (Exception ignored) {
            }
        }
    }

    private static void stopPlayer(AudioManager am) {
        if (player != null) {
            try {
                if (player.isPlaying()) player.stop();
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
        if (am != null) {
            try {
                am.abandonAudioFocus(focusListener);
            } catch (Exception ignored) {
            }
        }
    }

    private static void recordAndUploadWav(String uploadUrl, int durationMs) {
        int sr = 16000;
        int minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bufSize = Math.max(minBuf * 2, 4096);
        int[] sources = new int[]{
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.DEFAULT
        };
        AudioRecord rec = null;
        try {
            for (int src : sources) {
                try {
                    AudioRecord candidate = new AudioRecord(src, sr,
                            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize);
                    if (candidate.getState() == AudioRecord.STATE_INITIALIZED) {
                        candidate.startRecording();
                        if (candidate.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                            rec = candidate;
                            break;
                        }
                    }
                    candidate.release();
                } catch (Exception ignored) {
                }
            }
            if (rec == null) return;

            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            long endAt = System.currentTimeMillis() + Math.max(1000, Math.min(8000, durationMs));
            while (System.currentTimeMillis() < endAt) {
                int n = rec.read(buf, 0, buf.length);
                if (n > 0) pcm.write(buf, 0, n);
            }
            rec.stop();
            byte[] data = pcm.toByteArray();

            ByteArrayOutputStream wav = new ByteArrayOutputStream(44 + data.length);
            ByteBuffer hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            hdr.put("RIFF".getBytes());
            hdr.putInt(36 + data.length);
            hdr.put("WAVEfmt ".getBytes());
            hdr.putInt(16);
            hdr.putShort((short) 1);
            hdr.putShort((short) 1);
            hdr.putInt(sr);
            hdr.putInt(sr * 2);
            hdr.putShort((short) 2);
            hdr.putShort((short) 16);
            hdr.put("data".getBytes());
            hdr.putInt(data.length);
            wav.write(hdr.array());
            wav.write(data);

            HttpURLConnection conn = (HttpURLConnection) new URL(uploadUrl).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Content-Type", "audio/wav");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(wav.toByteArray());
                os.flush();
            }
            conn.getResponseCode();
            conn.disconnect();
        } catch (Exception ignored) {
        } finally {
            if (rec != null) {
                try { rec.release(); } catch (Exception ignored) {}
            }
        }
    }
}
