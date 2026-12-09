package com.capable.geniehome;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.Base64;
import android.util.Log;
import android.util.Range;
import android.view.Surface;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight headless Camera2 + Hardware H.264 MediaCodec -> RTSP Server (port 8554).
 * URL: rtsp://<speaker-ip>:8554/live
 * On-demand camera capture: opens Camera2 when clients connect, closes after last client leaves.
 */
public class RtspServerService extends Service {
    private static final String TAG = "GenieRTSP";
    public static final int RTSP_PORT = 8554;
    private static final int WIDTH = 640;
    private static final int HEIGHT = 480;
    private static final int FPS = 10;
    private static final int BITRATE = 320_000;
    private static final int MAX_RTP_PAYLOAD = 1360;

    private volatile boolean serverRunning = false;
    private ServerSocket serverSocket;
    private final CopyOnWriteArrayList<RtspClient> clients = new CopyOnWriteArrayList<>();

    private final Object captureLock = new Object();
    private volatile boolean capturing = false;
    private HandlerThread camThread;
    private Handler camHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private MediaCodec encoder;
    private Surface encoderSurface;
    private Thread drainThread;

    private volatile byte[] spsNal = null;
    private volatile byte[] ppsNal = null;
    private volatile CountDownLatch spsPpsLatch = new CountDownLatch(1);
    private final Handler mainStopHandler = new Handler();
    private final Runnable delayedStopCapture = () -> {
        if (clients.isEmpty()) {
            stopCapture();
        }
    };

    public static void ensureStarted(Context ctx) {
        try {
            Intent it = new Intent(ctx, RtspServerService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(it);
            } else {
                ctx.startService(it);
            }
        } catch (Throwable t) {
            Log.e(TAG, "ensureStarted err: " + t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startForegroundNotif();
        startRtspServer();
    }

    private void startForegroundNotif() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                String chId = "genie_rtsp_ch";
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) {
                    NotificationChannel ch = new NotificationChannel(chId, "Genie RTSP", NotificationManager.IMPORTANCE_MIN);
                    nm.createNotificationChannel(ch);
                }
                Notification n = new Notification.Builder(this, chId)
                        .setContentTitle("GenieHome RTSP")
                        .setContentText("rtsp://0.0.0.0:8554/live")
                        .setSmallIcon(android.R.drawable.ic_menu_camera)
                        .build();
                startForeground(1085, n);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!serverRunning) startRtspServer();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startRtspServer() {
        if (serverRunning) return;
        serverRunning = true;
        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(RTSP_PORT);
                serverSocket.setReuseAddress(true);
                Log.i(TAG, "RTSP server listening on :" + RTSP_PORT);
                while (serverRunning) {
                    Socket sock = serverSocket.accept();
                    sock.setTcpNoDelay(true);
                    sock.setSendBufferSize(256 * 1024);
                    new Thread(new RtspClient(sock), "rtsp-client").start();
                }
            } catch (Throwable t) {
                Log.e(TAG, "RTSP server loop stopped: " + t);
            } finally {
                serverRunning = false;
            }
        }, "rtsp-accept").start();
    }

    private void ensureCaptureRunning() {
        mainStopHandler.removeCallbacks(delayedStopCapture);
        synchronized (captureLock) {
            if (capturing) return;
            capturing = true;
            spsNal = null;
            ppsNal = null;
            spsPpsLatch = new CountDownLatch(1);
            try {
                camThread = new HandlerThread("rtsp-cam");
                camThread.start();
                camHandler = new Handler(camThread.getLooper());

                MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT);
                fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                fmt.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
                fmt.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
                fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                fmt.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);

                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                encoderSurface = encoder.createInputSurface();
                encoder.start();

                drainThread = new Thread(this::drainEncoderLoop, "rtsp-drain");
                drainThread.start();

                CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
                String camId = "0";
                String[] ids = cm.getCameraIdList();
                if (ids != null && ids.length > 0) {
                    camId = ids[0];
                    for (String id : ids) {
                        CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                        Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                        if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                            camId = id;
                            break;
                        }
                    }
                }
                final String selectedCamId = camId;
                cm.openCamera(selectedCamId, new CameraDevice.StateCallback() {
                    @Override
                    public void onOpened(CameraDevice camera) {
                        cameraDevice = camera;
                        try {
                            CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                            b.addTarget(encoderSurface);
                            b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                            try {
                                CameraCharacteristics cc = cm.getCameraCharacteristics(selectedCamId);
                                Range<Integer>[] ranges = cc.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
                                if (ranges != null) {
                                    Range<Integer> best = null;
                                    for (Range<Integer> r : ranges) {
                                        if (r.getUpper() <= 20 && (best == null || r.getUpper() > best.getUpper())) {
                                            best = r;
                                        }
                                    }
                                    if (best != null) {
                                        b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, best);
                                        Log.i(TAG, "Locked FPS range: " + best);
                                    }
                                }
                            } catch (Throwable ignored) {}
                            camera.createCaptureSession(Collections.singletonList(encoderSurface), new CameraCaptureSession.StateCallback() {
                                @Override
                                public void onConfigured(CameraCaptureSession session) {
                                    captureSession = session;
                                    try {
                                        session.setRepeatingRequest(b.build(), null, camHandler);
                                        Log.i(TAG, "Camera2 -> H.264 capture started");
                                    } catch (Throwable e) {
                                        Log.e(TAG, "setRepeatingRequest err: " + e);
                                    }
                                }

                                @Override
                                public void onConfigureFailed(CameraCaptureSession session) {
                                    Log.e(TAG, "Camera2 session configure failed");
                                    stopCapture();
                                }
                            }, camHandler);
                        } catch (Throwable e) {
                            Log.e(TAG, "onOpened err: " + e);
                            stopCapture();
                        }
                    }

                    @Override
                    public void onDisconnected(CameraDevice camera) {
                        stopCapture();
                    }

                    @Override
                    public void onError(CameraDevice camera, int error) {
                        Log.e(TAG, "Camera2 error: " + error);
                        stopCapture();
                    }
                }, camHandler);
            } catch (Throwable t) {
                Log.e(TAG, "ensureCaptureRunning failed: " + t);
                stopCapture();
            }
        }
    }

    private void scheduleStopIfIdle() {
        if (clients.isEmpty()) {
            mainStopHandler.removeCallbacks(delayedStopCapture);
            mainStopHandler.postDelayed(delayedStopCapture, 4000);
        }
    }

    private void stopCapture() {
        synchronized (captureLock) {
            if (!capturing) return;
            capturing = false;
            try { if (captureSession != null) captureSession.close(); } catch (Throwable ignored) {}
            captureSession = null;
            try { if (cameraDevice != null) cameraDevice.close(); } catch (Throwable ignored) {}
            cameraDevice = null;
            try { if (encoder != null) { encoder.stop(); encoder.release(); } } catch (Throwable ignored) {}
            encoder = null;
            try { if (encoderSurface != null) encoderSurface.release(); } catch (Throwable ignored) {}
            encoderSurface = null;
            try { if (camThread != null) camThread.quitSafely(); } catch (Throwable ignored) {}
            camThread = null;
            camHandler = null;
            Log.i(TAG, "Camera2 -> H.264 capture stopped");
        }
    }

    private void drainEncoderLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (capturing && encoder != null) {
            try {
                int idx = encoder.dequeueOutputBuffer(info, 25_000);
                if (idx >= 0) {
                    ByteBuffer buf = encoder.getOutputBuffer(idx);
                    if (buf != null && info.size > 0) {
                        byte[] raw = new byte[info.size];
                        buf.position(info.offset);
                        buf.get(raw);
                        long rtpTs = (info.presentationTimeUs * 90L) / 1000L;
                        List<byte[]> nals = splitAnnexBNals(raw);
                        for (byte[] nal : nals) {
                            if (nal.length == 0) continue;
                            int nalType = nal[0] & 0x1F;
                            if (nalType == 7) {
                                spsNal = nal;
                                if (ppsNal != null) spsPpsLatch.countDown();
                            } else if (nalType == 8) {
                                ppsNal = nal;
                                if (spsNal != null) spsPpsLatch.countDown();
                            }
                            if (nalType == 5) {
                                // Always prepend SPS+PPS before IDR keyframe
                                if (spsNal != null) broadcastNal(spsNal, rtpTs, false);
                                if (ppsNal != null) broadcastNal(ppsNal, rtpTs, false);
                            }
                            if (nalType != 7 && nalType != 8) {
                                broadcastNal(nal, rtpTs, true);
                            }
                        }
                    }
                    encoder.releaseOutputBuffer(idx, false);
                }
            } catch (Throwable t) {
                if (capturing) Log.e(TAG, "drain err: " + t);
                break;
            }
        }
    }

    private void broadcastNal(byte[] nal, long rtpTs, boolean marker) {
        for (RtspClient c : clients) {
            if (c.playing) {
                c.enqueueNal(nal, rtpTs, marker);
            }
        }
    }

    private static List<byte[]> splitAnnexBNals(byte[] data) {
        List<byte[]> out = new ArrayList<>();
        int n = data.length;
        int start = -1;
        int i = 0;
        while (i < n) {
            int scLen = 0;
            if (i + 3 < n && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1) {
                scLen = 4;
            } else if (i + 2 < n && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                scLen = 3;
            }
            if (scLen > 0) {
                if (start >= 0 && i > start) {
                    out.add(Arrays.copyOfRange(data, start, i));
                }
                i += scLen;
                start = i;
            } else {
                i++;
            }
        }
        if (start >= 0 && n > start) {
            out.add(Arrays.copyOfRange(data, start, n));
        } else if (start < 0 && n > 0) {
            out.add(data);
        }
        return out;
    }

    private class RtspClient implements Runnable {
        private final Socket sock;
        private OutputStream out;
        private volatile boolean alive = true;
        volatile boolean playing = false;
        private boolean useTcp = true;
        private int tcpChannel = 0;
        private int udpPort = 0;
        private DatagramSocket udpSock;
        private InetAddress clientAddr;
        private int rtpSeq = 1;
        private final int ssrc = (int) (System.nanoTime() & 0x7FFFFFFF);
        private final String sessionId = String.valueOf(100000 + (Math.abs((int) System.nanoTime()) % 899999));
        private final LinkedBlockingQueue<byte[]> sendQueue = new LinkedBlockingQueue<>(320);
        private Thread senderThread;
        private boolean sentFirstKeyframe = false;

        RtspClient(Socket sock) {
            this.sock = sock;
            this.clientAddr = sock.getInetAddress();
        }

        void enqueueNal(byte[] nal, long rtpTs, boolean marker) {
            int nalType = nal[0] & 0x1F;
            if (!sentFirstKeyframe) {
                if (nalType == 7 || nalType == 8 || nalType == 5) {
                    if (nalType == 5) sentFirstKeyframe = true;
                } else {
                    return;
                }
            }
            if (nal.length <= MAX_RTP_PAYLOAD) {
                enqueueRtp(buildRtp(nal, 0, nal.length, rtpTs, marker));
            } else {
                int nalHdr = nal[0] & 0xFF;
                int fuIndicator = (nalHdr & 0xE0) | 28; // FU-A
                int offset = 1;
                int remaining = nal.length - 1;
                boolean first = true;
                while (remaining > 0) {
                    int chunk = Math.min(remaining, MAX_RTP_PAYLOAD - 2);
                    boolean last = (remaining - chunk) == 0;
                    byte[] payload = new byte[chunk + 2];
                    payload[0] = (byte) fuIndicator;
                    int fuHdr = nalType;
                    if (first) fuHdr |= 0x80;
                    if (last) fuHdr |= 0x40;
                    payload[1] = (byte) fuHdr;
                    System.arraycopy(nal, offset, payload, 2, chunk);
                    enqueueRtp(buildRtp(payload, 0, payload.length, rtpTs, marker && last));
                    offset += chunk;
                    remaining -= chunk;
                    first = false;
                }
            }
        }

        private byte[] buildRtp(byte[] payload, int off, int len, long ts, boolean marker) {
            byte[] pkt = new byte[12 + len];
            pkt[0] = (byte) 0x80;
            pkt[1] = (byte) ((marker ? 0x80 : 0x00) | 96);
            int seq = rtpSeq++ & 0xFFFF;
            pkt[2] = (byte) ((seq >> 8) & 0xFF);
            pkt[3] = (byte) (seq & 0xFF);
            pkt[4] = (byte) ((ts >> 24) & 0xFF);
            pkt[5] = (byte) ((ts >> 16) & 0xFF);
            pkt[6] = (byte) ((ts >> 8) & 0xFF);
            pkt[7] = (byte) (ts & 0xFF);
            pkt[8] = (byte) ((ssrc >> 24) & 0xFF);
            pkt[9] = (byte) ((ssrc >> 16) & 0xFF);
            pkt[10] = (byte) ((ssrc >> 8) & 0xFF);
            pkt[11] = (byte) (ssrc & 0xFF);
            System.arraycopy(payload, off, pkt, 12, len);
            return pkt;
        }

        private void enqueueRtp(byte[] rtp) {
            if (!sendQueue.offer(rtp)) {
                sendQueue.poll();
                sendQueue.offer(rtp);
            }
        }

        private void startSender() {
            if (senderThread != null) return;
            senderThread = new Thread(() -> {
                try {
                    while (alive) {
                        byte[] rtp = sendQueue.poll(500, TimeUnit.MILLISECONDS);
                        if (rtp == null || !playing) continue;
                        if (useTcp) {
                            byte[] frame = new byte[4 + rtp.length];
                            frame[0] = '$';
                            frame[1] = (byte) tcpChannel;
                            frame[2] = (byte) ((rtp.length >> 8) & 0xFF);
                            frame[3] = (byte) (rtp.length & 0xFF);
                            System.arraycopy(rtp, 0, frame, 4, rtp.length);
                            synchronized (sock) {
                                out.write(frame);
                                // Flush once per video frame (RTP marker bit set) to cut Wi-Fi packets 5x
                                if ((rtp[1] & 0x80) != 0) {
                                    out.flush();
                                }
                            }
                        } else if (udpSock != null && udpPort > 0) {
                            udpSock.send(new DatagramPacket(rtp, rtp.length, clientAddr, udpPort));
                        }
                    }
                } catch (Throwable ignored) {
                    alive = false;
                }
            }, "rtsp-sender");
            senderThread.start();
        }

        @Override
        public void run() {
            clients.add(this);
            try {
                BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream()));
                out = new BufferedOutputStream(sock.getOutputStream(), 16384);
                while (alive) {
                    String reqLine = in.readLine();
                    if (reqLine == null) break;
                    if (reqLine.trim().isEmpty()) continue;
                    // Skip interleaved RTCP bytes if any
                    if (reqLine.startsWith("$")) continue;

                    String[] parts = reqLine.split(" ");
                    if (parts.length < 2) continue;
                    String method = parts[0];
                    String uri = parts[1];
                    String cseq = "1";
                    String transport = "";
                    String line;
                    while ((line = in.readLine()) != null && !line.isEmpty()) {
                        String low = line.toLowerCase();
                        if (low.startsWith("cseq:")) cseq = line.substring(5).trim();
                        else if (low.startsWith("transport:")) transport = line.substring(10).trim();
                    }

                    if ("OPTIONS".equals(method)) {
                        sendResp("RTSP/1.0 200 OK\r\nCSeq: " + cseq + "\r\nPublic: OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN, GET_PARAMETER\r\n\r\n");
                    } else if ("DESCRIBE".equals(method)) {
                        ensureCaptureRunning();
                        spsPpsLatch.await(2500, TimeUnit.MILLISECONDS);
                        String fmtp = "a=fmtp:96 packetization-mode=1";
                        if (spsNal != null && ppsNal != null) {
                            String spsB64 = Base64.encodeToString(spsNal, Base64.NO_WRAP);
                            String ppsB64 = Base64.encodeToString(ppsNal, Base64.NO_WRAP);
                            fmtp += ";sprop-parameter-sets=" + spsB64 + "," + ppsB64;
                        }
                        String sdp = "v=0\r\n"
                                + "o=- 0 0 IN IP4 " + sock.getLocalAddress().getHostAddress() + "\r\n"
                                + "s=TmallGenie Camera\r\n"
                                + "c=IN IP4 0.0.0.0\r\n"
                                + "t=0 0\r\n"
                                + "m=video 0 RTP/AVP 96\r\n"
                                + "a=rtpmap:96 H264/90000\r\n"
                                + fmtp + "\r\n"
                                + "a=control:track0\r\n";
                        sendResp("RTSP/1.0 200 OK\r\nCSeq: " + cseq + "\r\nContent-Base: " + uri + "/\r\nContent-Type: application/sdp\r\nContent-Length: " + sdp.length() + "\r\n\r\n" + sdp);
                    } else if ("SETUP".equals(method)) {
                        String respTransport;
                        if (transport.contains("TCP") || transport.contains("interleaved")) {
                            useTcp = true;
                            Matcher m = Pattern.compile("interleaved=(\\d+)").matcher(transport);
                            tcpChannel = m.find() ? Integer.parseInt(m.group(1)) : 0;
                            respTransport = "RTP/AVP/TCP;unicast;interleaved=" + tcpChannel + "-" + (tcpChannel + 1);
                        } else {
                            useTcp = false;
                            Matcher m = Pattern.compile("client_port=(\\d+)").matcher(transport);
                            udpPort = m.find() ? Integer.parseInt(m.group(1)) : 50000;
                            udpSock = new DatagramSocket();
                            respTransport = "RTP/AVP;unicast;client_port=" + udpPort + "-" + (udpPort + 1) + ";server_port=" + udpSock.getLocalPort() + "-" + (udpSock.getLocalPort() + 1);
                        }
                        sendResp("RTSP/1.0 200 OK\r\nCSeq: " + cseq + "\r\nTransport: " + respTransport + "\r\nSession: " + sessionId + ";timeout=60\r\n\r\n");
                    } else if ("PLAY".equals(method)) {
                        ensureCaptureRunning();
                        sendResp("RTSP/1.0 200 OK\r\nCSeq: " + cseq + "\r\nRange: npt=0.000-\r\nSession: " + sessionId + "\r\n\r\n");
                        playing = true;
                        startSender();
                    } else if ("GET_PARAMETER".equals(method)) {
                        sendResp("RTSP/1.0 200 OK\r\nCSeq: " + cseq + "\r\nSession: " + sessionId + "\r\n\r\n");
                    } else if ("TEARDOWN".equals(method)) {
                        sendResp("RTSP/1.0 200 OK\r\nCSeq: " + cseq + "\r\nSession: " + sessionId + "\r\n\r\n");
                        break;
                    } else {
                        sendResp("RTSP/1.0 200 OK\r\nCSeq: " + cseq + "\r\n\r\n");
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                alive = false;
                playing = false;
                clients.remove(this);
                try { sock.close(); } catch (Throwable ignored) {}
                try { if (udpSock != null) udpSock.close(); } catch (Throwable ignored) {}
                scheduleStopIfIdle();
            }
        }

        private void sendResp(String resp) throws IOException {
            synchronized (sock) {
                out.write(resp.getBytes("UTF-8"));
                out.flush();
            }
        }
    }

    @Override
    public void onDestroy() {
        serverRunning = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Throwable ignored) {}
        stopCapture();
        super.onDestroy();
    }
}
