package com.patricia.overlay;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import android.util.Log;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;

import java.util.concurrent.Executor;

/**
 * Accessibility service that only provides screen screenshots to the overlay.
 * It does not read window content, text, or input events.
 */
public final class PatriciaAccessibilityService extends AccessibilityService {

    private static final String TAG = "PatriciaOverlay";

    public static final int ERROR_NO_ACCESS = ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS;
    public static final int ERROR_INTERVAL_SHORT = ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT;

    public interface CaptureCallback {
        void onCaptured(Bitmap bitmap);

        void onFailed(int errorCode, String message);
    }

    private static volatile PatriciaAccessibilityService instance;

    public static PatriciaAccessibilityService getInstance() {
        return instance;
    }

    public static boolean isConnected() {
        return instance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Not used: the service only takes screenshots.
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /** Takes one screenshot of the default display and returns a software Bitmap. */
    public void captureScreen(Executor executor, CaptureCallback callback) {
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, executor, new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult screenshot) {
                    Bitmap bitmap = null;
                    try (HardwareBuffer buffer = screenshot.getHardwareBuffer()) {
                        Bitmap wrapped = Bitmap.wrapHardwareBuffer(buffer, screenshot.getColorSpace());
                        if (wrapped != null) {
                            bitmap = wrapped.copy(Bitmap.Config.ARGB_8888, false);
                            wrapped.recycle();
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "Screenshot conversion failed", e);
                    }
                    if (bitmap == null) {
                        callback.onFailed(0, "Could not convert the screenshot.");
                    } else {
                        callback.onCaptured(bitmap);
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    callback.onFailed(errorCode, describeError(errorCode));
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "takeScreenshot failed", e);
            callback.onFailed(0, "Screen read failed: " + e.getMessage());
        }
    }

    private static String describeError(int code) {
        if (code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            return "Screen read too fast";
        }
        if (code == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
            return "Accessibility service is off";
        }
        if (code == ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR) {
            return "Screen read failed";
        }
        return "Screen read failed (" + code + ")";
    }
}
