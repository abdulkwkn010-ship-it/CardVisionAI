package com.cardvision.automation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

public class ScreenCaptureService extends Service {
    static final String ACTION_START = "com.cardvision.automation.START_CAPTURE";
    static final String ACTION_STOP = "com.cardvision.automation.STOP_CAPTURE";
    static final String EXTRA_RESULT_CODE = "resultCode";
    static final String EXTRA_RESULT_DATA = "resultData";
    private static final String CHANNEL_ID = "cardvision_capture";
    private static final String TAG = "CardVisionAI";
    private static final int NOTIFICATION_ID = 1;

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private Handler handler;
    private HandlerThread analysisThread;
    private Handler analysisHandler;
    private int candidateStreak;
    private float pendingCandidateX;
    private float pendingCandidateY;
    private float pendingBaseX;
    private float pendingBaseY;
    private long lastAnalysisTime;
    private long lastCandidateTime;
    private long lastMissTime;
    private long confirmedFrameSignature;
    private float lastCandidateX;
    private float lastCandidateY;
    private float lastBaseX;
    private float lastBaseY;
    private float lastBaseWidth;
    private float lastBaseHeight;
    private float lastCandidateWidth;
    private float lastCandidateHeight;
    private float pendingCandidateWidth;
    private float pendingCandidateHeight;
    private boolean hasRecentCandidate;
    private boolean stopping;

    private final MediaProjection.Callback projectionCallback =
            new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    Log.i(TAG, "Screen capture permission revoked by Android.");
                    stopCapture(false);
                }
            };

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        analysisThread = new HandlerThread("CardVision-Analysis");
        analysisThread.start();
        analysisHandler = new Handler(analysisThread.getLooper());
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(intent.getAction())) {
            stopCapture(true);
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction()) || projection != null) {
            return START_NOT_STICKY;
        }

        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent resultData;
        if (Build.VERSION.SDK_INT >= 33) {
            resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent.class);
        } else {
            resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        }
        if (resultData == null) {
            Log.e(TAG, "Missing screen-capture permission data.");
            stopSelf();
            return START_NOT_STICKY;
        }

        try {
            Notification notification = new Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle("CardVision AI")
                    .setContentText("Screen capture and visual analysis are active")
                    .setSmallIcon(android.R.drawable.ic_menu_camera)
                    .build();

            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }

            MediaProjectionManager manager = (MediaProjectionManager)
                    getSystemService(MEDIA_PROJECTION_SERVICE);
            projection = manager.getMediaProjection(resultCode, resultData);
            if (projection == null) throw new IllegalStateException("MediaProjection unavailable");

            projection.registerCallback(projectionCallback, handler);
            startCapture();
        } catch (Exception e) {
            Log.e(TAG, "Unable to initialize screen capture.", e);
            stopCapture(true);
        }
        return START_NOT_STICKY;
    }

    private void startCapture() {
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics metrics = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(metrics);

        imageReader = ImageReader.newInstance(
                metrics.widthPixels, metrics.heightPixels,
                PixelFormat.RGBA_8888, 2);

        imageReader.setOnImageAvailableListener(reader -> {
            Image image = null;
            try {
                image = reader.acquireLatestImage();
                if (image != null) {
                    long now = android.os.SystemClock.elapsedRealtime();
                    // Allow up to 10 analysis attempts per second; actual rate depends on processing time.
                    if (now - lastAnalysisTime >= 100) {
                        lastAnalysisTime = now;
                        long analysisStarted = android.os.SystemClock.elapsedRealtime();
                        FrameAnalyzer.MatchResult result = FrameProcessor.process(image);
                        long analysisDuration = android.os.SystemClock.elapsedRealtime() - analysisStarted;
                        Log.i(TAG, result.message + " Features matched: " + result.goodMatches
                                + " Analysis time: " + analysisDuration + "ms");
                        updateCaptureNotification(result);

                        // Remove the previous round's highlight when the card layout changes.
                        if (hasRecentCandidate && result.cardsFound
                                && result.frameSignature != 0L
                                && confirmedFrameSignature != 0L
                                && Long.bitCount(result.frameSignature ^ confirmedFrameSignature) >= 6) {
                            hasRecentCandidate = false;
                            candidateStreak = 0;
                            lastMissTime = 0;
                            // Rebase the signature immediately. Without this, every frame
                            // of the new round is compared with the OLD round signature,
                            // repeatedly resetting candidateStreak so a valid match can
                            // almost never reach the two-frame confirmation threshold.
                            confirmedFrameSignature = result.frameSignature;
                            TapAccessibilityService.hideCandidateBox();
                        }

                        if (result.candidateFound && result.yourCardPoint != null) {
                            float x = result.yourCardPoint.x;
                            float y = result.yourCardPoint.y;
                            float dx = x - pendingCandidateX;
                            float dy = y - pendingCandidateY;
                            float baseDx = result.basePoint == null ? Float.MAX_VALUE : result.basePoint.x - pendingBaseX;
                            float baseDy = result.basePoint == null ? Float.MAX_VALUE : result.basePoint.y - pendingBaseY;
                            boolean sameRegion = candidateStreak > 0
                                    && result.basePoint != null
                                    && dx * dx + dy * dy <= 55 * 55
                                    && baseDx * baseDx + baseDy * baseDy <= 55 * 55;
                            candidateStreak = sameRegion ? candidateStreak + 1 : 1;
                            pendingCandidateX = x;
                            pendingCandidateY = y;
                            pendingBaseX = result.basePoint.x;
                            pendingBaseY = result.basePoint.y;
                            pendingCandidateWidth = result.candidateWidth;
                            pendingCandidateHeight = result.candidateHeight;

                            // Require the same region in consecutive analyses before showing it.
                            if (candidateStreak >= 2) {
                                lastCandidateX = x;
                                lastCandidateY = y;
                                lastBaseX = result.basePoint.x;
                                lastBaseY = result.basePoint.y;
                                lastBaseWidth = result.baseCandidateWidth;
                                lastBaseHeight = result.baseCandidateHeight;
                                lastCandidateWidth = pendingCandidateWidth;
                                lastCandidateHeight = pendingCandidateHeight;
                                lastCandidateTime = now;
                                lastMissTime = 0;
                                confirmedFrameSignature = result.frameSignature;
                                hasRecentCandidate = true;
                                TapAccessibilityService.showCandidateBoxes(lastBaseX, lastBaseY, lastBaseWidth, lastBaseHeight,
                                        lastCandidateX, lastCandidateY, lastCandidateWidth, lastCandidateHeight);
                            }
                        } else {
                            // A weak frame must not make a confirmed highlight flicker.
                            // Retain it while the two card circles are still visible.
                            if (lastMissTime == 0) lastMissTime = now;
                            long missDuration = now - lastMissTime;
                            boolean keepTarget = hasRecentCandidate
                                    && ((result.cardsFound && missDuration <= 300)
                                    || (!result.cardsFound && missDuration <= 300));
                            if (keepTarget) {
                                TapAccessibilityService.showCandidateBoxes(lastBaseX, lastBaseY, lastBaseWidth, lastBaseHeight,
                                        lastCandidateX, lastCandidateY, lastCandidateWidth, lastCandidateHeight);
                            } else {
                                hasRecentCandidate = false;
                                candidateStreak = 0;
                                lastMissTime = 0;
                                TapAccessibilityService.hideCandidateBox();
                            }
                        }
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Error processing screen frame.", e);
            } finally {
                if (image != null) image.close();
            }
        }, analysisHandler);

        virtualDisplay = projection.createVirtualDisplay(
                "CardVisionCapture",
                metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, analysisHandler);

        if (virtualDisplay == null) {
            throw new IllegalStateException("Could not create virtual display");
        }
        Log.i(TAG, "Capture initialized: " + metrics.widthPixels + "x" + metrics.heightPixels);
    }

    private void updateCaptureNotification(FrameAnalyzer.MatchResult result) {
        String status;
        if (!result.cardsFound) status = "Looking for BASE and YOUR CARD";
        else if (result.candidateFound || (hasRecentCandidate && android.os.SystemClock.elapsedRealtime() - lastCandidateTime <= 2500)) status = "Possible match highlighted - please verify";
        else status = "Cards located; searching for shared symbol";
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("CardVision AI is running")
                .setContentText(status)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOnlyAlertOnce(true).build();
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.notify(NOTIFICATION_ID, notification);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Screen Capture", NotificationManager.IMPORTANCE_LOW);
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(channel);
        }
    }

    private void stopCapture(boolean stopProjection) {
        if (stopping) return;
        stopping = true;
        hasRecentCandidate = false;
        candidateStreak = 0;
        TapAccessibilityService.hideCandidateBox();

        if (virtualDisplay != null) {
            virtualDisplay.release();
            virtualDisplay = null;
        }
        if (imageReader != null) {
            imageReader.setOnImageAvailableListener(null, null);
            imageReader.close();
            imageReader = null;
        }
        if (analysisThread != null) {
            analysisThread.quitSafely();
            analysisThread = null;
            analysisHandler = null;
        }
        MediaProjection old = projection;
        projection = null;
        if (stopProjection && old != null) old.stop();

        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (!stopping) stopCapture(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
