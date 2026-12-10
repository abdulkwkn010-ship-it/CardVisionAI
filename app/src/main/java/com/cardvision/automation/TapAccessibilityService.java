package com.cardvision.automation;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Build;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/**
 * User-enabled accessibility bridge for future verified match taps.
 * No gestures are issued automatically in this foundation build.
 */
public class TapAccessibilityService extends AccessibilityService {
    private static final String TAG = "CardVisionAI-Tap";
    private static TapAccessibilityService instance;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "Tap accessibility service connected.");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Game-screen recognition is handled by the screen-capture pipeline.
    }

    @Override
    public void onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted.");
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    public static boolean isConnected() {
        return instance != null;
    }

    /**
     * Dispatches one short tap at screen coordinates.
     * Caller must only invoke this after a verified match coordinate exists.
     */
    public static boolean tap(float x, float y) {
        if (instance == null || Build.VERSION.SDK_INT < 24) return false;

        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, 80);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(stroke)
                .build();

        return instance.dispatchGesture(gesture, null, null);
    }
}
