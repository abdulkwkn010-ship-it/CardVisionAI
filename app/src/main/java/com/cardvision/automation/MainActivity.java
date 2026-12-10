package com.cardvision.automation;

import android.app.Activity;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.view.accessibility.AccessibilityManager;
import android.content.ComponentName;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.provider.Settings;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {
    private static final int REQUEST_CAPTURE = 1001;
    private MediaProjectionManager projectionManager;
    private TextView captureStatus;
    private TextView tappingStatus;
    private TextView activityLog;
    private Button startButton;
    private Button stopButton;
    private Button enableAccessibilityButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        captureStatus = findViewById(R.id.captureStatus);
        tappingStatus = findViewById(R.id.tappingStatus);
        activityLog = findViewById(R.id.activityLog);
        startButton = findViewById(R.id.startButton);
        stopButton = findViewById(R.id.stopButton);
        enableAccessibilityButton = findViewById(R.id.enableAccessibilityButton);

        enableAccessibilityButton.setOnClickListener(v -> {
            if (isTapServiceEnabled()) {
                activityLog.setText("Activity log: Tap permission is already enabled. Start screen capture next.");
            } else {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });

        projectionManager = (MediaProjectionManager)
                getSystemService(MEDIA_PROJECTION_SERVICE);

        startButton.setOnClickListener(v -> requestCapture());
        stopButton.setOnClickListener(v -> stopCapture());
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateAccessibilityStatus();
    }

    private boolean isTapServiceEnabled() {
        AccessibilityManager manager = (AccessibilityManager)
                getSystemService(ACCESSIBILITY_SERVICE);
        if (manager == null) return false;

        String expectedPackage = getPackageName();
        String expectedClass = new ComponentName(
                this, TapAccessibilityService.class).getClassName();

        for (AccessibilityServiceInfo info :
                manager.getEnabledAccessibilityServiceList(
                        AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (info.getResolveInfo() == null
                    || info.getResolveInfo().serviceInfo == null) continue;

            String servicePackage = info.getResolveInfo().serviceInfo.packageName;
            String serviceClass = info.getResolveInfo().serviceInfo.name;
            if (expectedPackage.equals(servicePackage)
                    && expectedClass.equals(serviceClass)) {
                return true;
            }
        }
        return false;
    }

    private void updateAccessibilityStatus() {
        boolean enabled = isTapServiceEnabled();
        tappingStatus.setText(enabled
                ? "Accessibility permission: Enabled"
                : "Accessibility permission: Not enabled");
        enableAccessibilityButton.setText(enabled
                ? "ACCESSIBILITY PERMISSION ENABLED"
                : "ENABLE ACCESSIBILITY PERMISSION");
    }

    private void requestCapture() {
        if (projectionManager == null) {
            activityLog.setText("Activity log: Screen capture is unavailable.");
            return;
        }
        activityLog.setText("Activity log: Waiting for your screen-capture permission.");
        startActivityForResult(
                projectionManager.createScreenCaptureIntent(),
                REQUEST_CAPTURE
        );
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CAPTURE) return;

        if (resultCode != Activity.RESULT_OK || data == null) {
            activityLog.setText("Activity log: Permission was not granted.");
            return;
        }

        Intent service = new Intent(this, ScreenCaptureService.class);
        service.setAction(ScreenCaptureService.ACTION_START);
        service.putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode);
        service.putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data);

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(service);
            } else {
                startService(service);
            }
            captureStatus.setText("Screen capture: Starting");
            activityLog.setText("Activity log: Capture service requested.");
            startButton.setEnabled(false);
            stopButton.setEnabled(true);
        } catch (Exception e) {
            activityLog.setText("Activity log: Could not start capture: " + e.getMessage());
            startButton.setEnabled(true);
            stopButton.setEnabled(false);
        }
    }

    private void stopCapture() {
        Intent service = new Intent(this, ScreenCaptureService.class);
        service.setAction(ScreenCaptureService.ACTION_STOP);
        startService(service);
        captureStatus.setText("Screen capture: Stopped");
        activityLog.setText("Activity log: Capture stopped.");
        startButton.setEnabled(true);
        stopButton.setEnabled(false);
    }
}
