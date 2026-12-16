package com.patricia.overlay;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.patricia.overlay.chess.Side;

import java.util.List;

/** Permission flow, settings, and launch screen. */
public final class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 41;
    private static final int REQ_NOTIFICATIONS = 42;

    private boolean pendingStart;

    private boolean sideWhite;
    private int thinkMs;
    private boolean threeLines;

    private TextView btnWhite;
    private TextView btnBlack;
    private TextView btnLines1;
    private TextView btnLines3;
    private TextView tvThinkValue;
    private SeekBar seekThink;
    private TextView btnStart;
    private View activeCard;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        sideWhite = Prefs.getSide(this).isWhite();
        thinkMs = Prefs.getThinkMs(this);
        threeLines = Prefs.getLines(this) >= 2;

        btnWhite = findViewById(R.id.btnWhite);
        btnBlack = findViewById(R.id.btnBlack);
        btnLines1 = findViewById(R.id.btnLines1);
        btnLines3 = findViewById(R.id.btnLines3);
        tvThinkValue = findViewById(R.id.tvThinkValue);
        seekThink = findViewById(R.id.seekThink);
        btnStart = findViewById(R.id.btnStart);
        activeCard = findViewById(R.id.activeCard);

        btnWhite.setOnClickListener(v -> {
            sideWhite = true;
            Prefs.setSide(this, Side.WHITE);
            updateSettingsUi();
        });
        btnBlack.setOnClickListener(v -> {
            sideWhite = false;
            Prefs.setSide(this, Side.BLACK);
            updateSettingsUi();
        });
        btnLines1.setOnClickListener(v -> {
            threeLines = false;
            Prefs.setLines(this, 1);
            updateSettingsUi();
        });
        btnLines3.setOnClickListener(v -> {
            threeLines = true;
            Prefs.setLines(this, 3);
            updateSettingsUi();
        });

        seekThink.setMax(18); // 500 ms .. 5000 ms in 250 ms steps
        seekThink.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                thinkMs = 500 + progress * 250;
                updateThinkLabel();
                if (fromUser) Prefs.setThinkMs(MainActivity.this, thinkMs);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        btnStart.setOnClickListener(v -> onStartClicked());
        findViewById(R.id.btnStop).setOnClickListener(v -> {
            stopService(new Intent(this, OverlayService.class));
            Prefs.setRunning(this, false);
            refreshRunningState();
            Toast.makeText(this, "Overlay stopped", Toast.LENGTH_SHORT).show();
        });

        updateSettingsUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingStart) {
            if (!Settings.canDrawOverlays(this)) {
                // Still waiting for the overlay permission.
            } else if (!isAccessibilityEnabled()) {
                // Still waiting for the accessibility service.
            } else {
                pendingStart = false;
                ensureNotificationThenCapture();
            }
        }
        refreshRunningState();
    }

    private void updateSettingsUi() {
        btnWhite.setBackground(Ui.pill(sideWhite, this));
        btnBlack.setBackground(Ui.pill(!sideWhite, this));
        Ui.setTextColorForPill(btnWhite, sideWhite);
        Ui.setTextColorForPill(btnBlack, !sideWhite);

        btnLines1.setBackground(Ui.pill(!threeLines, this));
        btnLines3.setBackground(Ui.pill(threeLines, this));
        Ui.setTextColorForPill(btnLines1, !threeLines);
        Ui.setTextColorForPill(btnLines3, threeLines);

        int progress = Math.max(0, Math.min(18, (thinkMs - 500) / 250));
        seekThink.setProgress(progress);
        updateThinkLabel();
    }

    private void updateThinkLabel() {
        tvThinkValue.setText(String.format(java.util.Locale.US, "%.2f s", thinkMs / 1000.0));
    }

    private void refreshRunningState() {
        boolean running = Prefs.isRunning(this);
        activeCard.setVisibility(running ? View.VISIBLE : View.GONE);
        btnStart.setText(running ? "Restart overlay" : "Start overlay");
    }

    private void onStartClicked() {
        Prefs.setSide(this, sideWhite ? Side.WHITE : Side.BLACK);
        Prefs.setThinkMs(this, thinkMs);
        Prefs.setLines(this, threeLines ? 3 : 1);

        if (!Settings.canDrawOverlays(this)) {
            pendingStart = true;
            Toast.makeText(this, "Allow display over other apps, then come back.", Toast.LENGTH_LONG).show();
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            }
            return;
        }
        continueStart();
    }

    private void continueStart() {
        if (!isAccessibilityEnabled()) {
            pendingStart = true;
            Toast.makeText(this, "Turn on Patricia Overlay in Accessibility, then come back.",
                    Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(this, "Open Settings > Accessibility and turn on Patricia Overlay.",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        pendingStart = false;
        ensureNotificationThenCapture();
    }

    private boolean isAccessibilityEnabled() {
        AccessibilityManager am = (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
        if (am == null) return false;
        List<AccessibilityServiceInfo> enabled =
                am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
        if (enabled == null) return false;
        String pkg = getPackageName();
        String cls = PatriciaAccessibilityService.class.getName();
        for (AccessibilityServiceInfo info : enabled) {
            if (info.getResolveInfo() == null || info.getResolveInfo().serviceInfo == null) continue;
            ServiceInfo si = info.getResolveInfo().serviceInfo;
            if (pkg.equals(si.packageName) && cls.equals(si.name)) return true;
        }
        return false;
    }

    private void ensureNotificationThenCapture() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
                && !Prefs.wasNotificationAsked(this)) {
            Prefs.setNotificationAsked(this);
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
            return;
        }
        launchCaptureConsent();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATIONS) {
            // The foreground service still runs if notifications are denied.
            launchCaptureConsent();
        }
    }

    private void launchCaptureConsent() {
        MediaProjectionManager manager =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        if (manager == null) {
            Toast.makeText(this, "Screen capture is not available on this device.", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent consent;
            if (Build.VERSION.SDK_INT >= 34) {
                // Ask for the whole screen only. Single-app capture can resize
                // and letterbox the image, which breaks board detection.
                consent = manager.createScreenCaptureIntent(
                        MediaProjectionConfig.createConfigForDefaultDisplay());
            } else {
                consent = manager.createScreenCaptureIntent();
            }
            startActivityForResult(consent, REQ_CAPTURE);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open the screen capture dialog.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode == RESULT_OK && data != null) {
            startOverlay(resultCode, data);
            return;
        }
        if (isAccessibilityEnabled()) {
            Toast.makeText(this, "Screen capture denied. Using accessibility screenshots, which are slower.",
                    Toast.LENGTH_LONG).show();
            startOverlay(0, null);
        } else {
            Toast.makeText(this, "Screen capture was not allowed. The overlay needs it to read the board.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void startOverlay(int resultCode, Intent data) {
        Intent service = OverlayService.startIntent(this, resultCode, data,
                sideWhite ? Side.WHITE : Side.BLACK, thinkMs, threeLines ? 3 : 1);
        startForegroundService(service);
        Prefs.setRunning(this, true);
        refreshRunningState();
        Toast.makeText(this, "Overlay started. Opening Lichess…", Toast.LENGTH_SHORT).show();
        openLichess();
    }

    /** Opens the Lichess app, or the Lichess website if the app is not installed. */
    private void openLichess() {
        Intent app = getPackageManager().getLaunchIntentForPackage("org.lichess.mobileapp");
        if (app != null) {
            try {
                startActivity(app);
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://lichess.org/")));
        } catch (Exception e) {
            Toast.makeText(this, "Open Lichess yourself on the starting board.", Toast.LENGTH_LONG).show();
            moveTaskToBack(true);
        }
    }
}
