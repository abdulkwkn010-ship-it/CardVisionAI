package com.cardvision.automation;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

/**
 * Accessibility bridge used only to draw a non-interactive candidate box.
 * Automatic gestures remain disabled; the user confirms by tapping manually.
 */
public class TapAccessibilityService extends AccessibilityService {
    private static final String TAG = "CardVisionAI-Tap";
    private static TapAccessibilityService instance;
    private WindowManager windowManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private CandidateOverlayView overlay;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        Log.i(TAG, "Accessibility overlay service connected.");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Screen recognition is handled by the MediaProjection pipeline.
    }

    @Override
    public void onInterrupt() {
        hideCandidateBox();
        Log.w(TAG, "Tap accessibility service interrupted.");
    }

    @Override
    public void onDestroy() {
        hideCandidateBox();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    public static boolean isConnected() {
        return instance != null;
    }

    /** Draws a visible box around a suspected match; it never taps the screen. */
    public static void showCandidateBox(float x, float y) {
        if (instance == null) return;
        instance.mainHandler.post(() -> instance.showOverlayOnMainThread(x, y));
    }

    /** Removes the candidate box when no match is currently detected. */
    public static void hideCandidateBox() {
        if (instance == null) return;
        instance.mainHandler.post(instance::removeOverlayOnMainThread);
    }

    private void showOverlayOnMainThread(float x, float y) {
        if (windowManager == null) return;
        if (overlay == null) {
            overlay = new CandidateOverlayView(this);
            int type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    android.graphics.PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            try {
                windowManager.addView(overlay, params);
            } catch (Exception e) {
                Log.e(TAG, "Could not display candidate box.", e);
                overlay = null;
                return;
            }
        }
        overlay.setCandidate(x, y);
    }

    private void removeOverlayOnMainThread() {
        if (overlay != null && windowManager != null) {
            try {
                windowManager.removeView(overlay);
            } catch (Exception ignored) {
                // The system may already have removed the accessibility overlay.
            }
            overlay = null;
        }
    }

    private static final class CandidateOverlayView extends View {
        private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float boxSize;
        private float centerX;
        private float centerY;

        CandidateOverlayView(TapAccessibilityService context) {
            super(context);
            setWillNotDraw(false);
            boxSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                    58, getResources().getDisplayMetrics());
            boxPaint.setColor(0xFFFF9800);
            boxPaint.setStyle(Paint.Style.STROKE);
            boxPaint.setStrokeWidth(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, 4, getResources().getDisplayMetrics()));
            labelPaint.setColor(0xFFFF9800);
            labelPaint.setStyle(Paint.Style.FILL);
            textPaint.setColor(0xFF202020);
            textPaint.setTextSize(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, 12, getResources().getDisplayMetrics()));
            textPaint.setFakeBoldText(true);
        }

        void setCandidate(float x, float y) {
            centerX = x;
            centerY = y;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float half = boxSize / 2f;
            RectF rect = new RectF(centerX - half, centerY - half,
                    centerX + half, centerY + half);
            canvas.drawRoundRect(rect, 12, 12, boxPaint);
            float labelWidth = textPaint.measureText("CHECK MATCH") + 20;
            RectF label = new RectF(rect.left, rect.top - 28,
                    rect.left + labelWidth, rect.top);
            canvas.drawRoundRect(label, 6, 6, labelPaint);
            canvas.drawText("CHECK MATCH", label.left + 10,
                    label.bottom - 8, textPaint);
        }
    }
}
