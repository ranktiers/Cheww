package com.patricia.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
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
import android.provider.Settings;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import com.patricia.overlay.chess.ChessPosition;
import com.patricia.overlay.chess.GameTracker;
import com.patricia.overlay.chess.Side;
import com.patricia.overlay.engine.PatriciaEngine;
import com.patricia.overlay.overlay.ArrowOverlayView;
import com.patricia.overlay.vision.BoardDetector;
import com.patricia.overlay.vision.PieceClassifier;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Foreground service that captures the screen, reads the board, asks Patricia
 * for moves, and draws the floating panel and arrows on top of other apps.
 */
public final class OverlayService extends Service {

    private static final String TAG = "PatriciaOverlay";
    private static final String ACTION_START = "com.patricia.overlay.action.START";
    private static final String EXTRA_RESULT_CODE = "result_code";
    private static final String EXTRA_RESULT_DATA = "result_data";
    private static final String EXTRA_SIDE = "side";
    private static final String EXTRA_THINK_MS = "think_ms";
    private static final String EXTRA_LINES = "lines";

    private static final String CHANNEL_ID = "patricia_overlay";
    private static final int NOTIFICATION_ID = 4101;

    private static final int CAPTURE_MAX_EDGE = 960;
    private static final long CAPTURE_PERIOD_FAST_MS = 140;
    private static final long CAPTURE_PERIOD_SLOW_MS = 650;
    private static final long ACCESSIBILITY_MIN_PERIOD_MS = 450;
    // Short hide time: about 4 frames at 60 Hz. The overlay only disappears
    // for this moment so a clean screenshot can be taken.
    private static final long HIDE_DELAY_MS = 60;
    // While the board is not found yet, the panel may sit on top of it. Hide
    // the panel for one clean capture every this many fast ticks.
    private static final int CLEAN_PROBE_EVERY = 6;

    private static final int TONE_INFO = 0xFF93C5FD;
    private static final int TONE_OK = 0xFF5EEAD4;
    private static final int TONE_WARN = 0xFFFBBF24;
    private static final int TONE_ERROR = 0xFFF87171;

    // Main-thread state.
    private WindowManager windowManager;
    private Handler mainHandler;
    private boolean destroyed;
    private int sessionGen;
    private PatriciaEngine engine;
    private MediaProjection mediaProjection;
    private MediaProjection.Callback projectionCallback;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private boolean usingProjection;
    private HandlerThread workerThread;
    private Handler workerHandler;

    private ArrowOverlayView arrowView;
    private WindowManager.LayoutParams arrowParams;
    private View panel;
    private WindowManager.LayoutParams panelParams;
    private TextView tvStatus, tvHeadline, tvHint;
    private View panelBody, panelHeader, btnCollapse;
    private TextView btnWhite, btnBlack;
    private TextView[] moveTexts = new TextView[3];
    private TextView[] scoreTexts = new TextView[3];
    private View[] moveRows = new View[3];

    private int screenW, screenH;
    private int capW, capH;
    private int statusBarHeight;
    private int thinkMs;
    private int linesCount;
    private volatile Side side = Side.WHITE;

    private final AtomicLong activeRequestId = new AtomicLong(0);
    private volatile int uiEpoch = 0;
    private volatile boolean sessionActive = false;
    private volatile boolean frameBusy = false;
    private volatile RectF boardScreenRect;
    private volatile Rect panelRectScreen = new Rect();
    private volatile ChessPosition currentPosition;
    private volatile boolean hasSuggestions = false;

    private String pendingEngineFen;
    private boolean autoPlaced;
    private boolean engineReady;
    private boolean panelCollapsed = false;
    private int probeCounter = 0;

    // Worker-thread state, guarded by visionLock.
    private final Object visionLock = new Object();
    private PieceClassifier classifier;
    private GameTracker tracker;
    private Frame lastProjectionFrame;
    private int lostCount = 0;
    private int rejectCount = 0;
    private int captureFailCount = 0;
    private int noAccessCount = 0;
    private String lastCalibrationMessage = "";

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sessionActive || destroyed || workerHandler == null) return;
            if (frameBusy) {
                workerHandler.postDelayed(this, 60);
                return;
            }
            frameBusy = true;
            final int epoch = uiEpoch;
            final boolean hideArrows = hasSuggestions && arrowView != null;
            boolean hidePanel = shouldHidePanel();
            if (!hidePanel && boardScreenRect == null && panel != null) {
                // Board not found yet and the panel may cover it: hide it for
                // one clean capture now and then.
                probeCounter++;
                hidePanel = (probeCounter % CLEAN_PROBE_EVERY) == 0;
            }
            final boolean hidePanelNow = hidePanel;
            if (hideArrows || hidePanelNow) {
                mainHandler.post(() -> {
                    if (!sessionActive || destroyed) return;
                    if (hideArrows && arrowView != null
                            && arrowView.getVisibility() != View.INVISIBLE) {
                        arrowView.setVisibility(View.INVISIBLE);
                    }
                    if (hidePanelNow && panel != null
                            && panel.getVisibility() != View.INVISIBLE) {
                        panel.setVisibility(View.INVISIBLE);
                    }
                });
                workerHandler.postDelayed(() -> {
                    if (sessionActive && !destroyed) {
                        captureFrame(epoch);
                    } else {
                        frameBusy = false;
                    }
                }, HIDE_DELAY_MS);
            } else {
                captureFrame(epoch);
            }
        }
    };

    public static Intent startIntent(Context context, int resultCode, Intent data,
                                     Side side, int thinkMs, int lines) {
        Intent intent = new Intent(context, OverlayService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_RESULT_CODE, resultCode);
        intent.putExtra(EXTRA_RESULT_DATA, data);
        intent.putExtra(EXTRA_SIDE, side.isWhite() ? "white" : "black");
        intent.putExtra(EXTRA_THINK_MS, thinkMs);
        intent.putExtra(EXTRA_LINES, lines);
        return intent;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        mainHandler = new Handler(Looper.getMainLooper());
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || "com.patricia.overlay.action.STOP".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        boolean haveProjection = resultCode == android.app.Activity.RESULT_OK && data != null;
        startForegroundNow(haveProjection);

        Side requestedSide = Side.fromPref(intent.getStringExtra(EXTRA_SIDE));
        int requestedThink = Math.max(400, Math.min(6000, intent.getIntExtra(EXTRA_THINK_MS, 1800)));
        int requestedLines = Math.max(1, Math.min(3, intent.getIntExtra(EXTRA_LINES, 3)));

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow display over other apps first.", Toast.LENGTH_LONG).show();
            Prefs.setRunning(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!haveProjection && !PatriciaAccessibilityService.isConnected()) {
            Toast.makeText(this, "Screen capture permission is missing.", Toast.LENGTH_LONG).show();
            Prefs.setRunning(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            startSession(requestedSide, requestedThink, requestedLines, resultCode, data);
        } catch (Exception e) {
            Log.e(TAG, "Could not start overlay session", e);
            Toast.makeText(this, "Could not start the overlay: " + e.getMessage(), Toast.LENGTH_LONG).show();
            shutdownSession();
            Prefs.setRunning(this, false);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        shutdownSession();
        Prefs.setRunning(this, false);
        super.onDestroy();
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Board overlay",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Keeps the Patricia 5.1 board overlay running.");
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    private void startForegroundNow(boolean projection) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, OverlayService.class)
                .setAction("com.patricia.overlay.action.STOP");
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_patricia)
                .setContentTitle("Patricia 5.1 is watching")
                .setContentText("Open Lichess on the starting board")
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build());
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        Notification notification = builder.build();
        if (projection) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    // ---------------------------------------------------------------------
    // Session setup and teardown
    // ---------------------------------------------------------------------

    private void startSession(Side requestedSide, int requestedThink, int requestedLines,
                              int resultCode, Intent data) {
        shutdownSession();
        sessionGen++;
        final int gen = sessionGen;
        side = requestedSide;
        thinkMs = requestedThink;
        linesCount = requestedLines;
        engineReady = false;
        pendingEngineFen = null;
        autoPlaced = false;
        panelCollapsed = false;
        probeCounter = 0;
        boardScreenRect = null;
        panelRectScreen = new Rect();
        frameBusy = false;
        hasSuggestions = false;
        currentPosition = null;
        uiEpoch++;
        synchronized (visionLock) {
            classifier = null;
            tracker = null;
            lastProjectionFrame = null;
            lostCount = 0;
            rejectCount = 0;
            captureFailCount = 0;
            noAccessCount = 0;
            lastCalibrationMessage = "";
        }

        measureScreen();
        statusBarHeight = getStatusBarHeightPx();
        float scale = Math.min(1f, CAPTURE_MAX_EDGE / (float) Math.max(screenW, screenH));
        capW = Math.max(64, Math.round(screenW * scale));
        capH = Math.max(64, Math.round(screenH * scale));

        workerThread = new HandlerThread("PatriciaVision");
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());

        // Capture: MediaProjection gives realtime frames. Accessibility screenshots
        // are the fallback when screen capture is not granted.
        usingProjection = false;
        if (resultCode == android.app.Activity.RESULT_OK && data != null) {
            MediaProjectionManager manager =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            mediaProjection = manager.getMediaProjection(resultCode, data);
            if (mediaProjection == null) {
                throw new IllegalStateException("Screen capture was not granted");
            }
            projectionCallback = new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    mainHandler.post(() -> {
                        if (gen == sessionGen && !destroyed && sessionActive) {
                            Toast.makeText(OverlayService.this,
                                    "Screen capture stopped by the system.", Toast.LENGTH_LONG).show();
                            stopSelf();
                        }
                    });
                }
            };
            mediaProjection.registerCallback(projectionCallback, mainHandler);
            // Capture at the native screen size so the system never has to
            // rescale or crop the mirrored display. The worker scales frames
            // down before recognition.
            imageReader = ImageReader.newInstance(screenW, screenH,
                    PixelFormat.RGBA_8888, 3);
            int densityDpi = getResources().getDisplayMetrics().densityDpi;
            virtualDisplay = mediaProjection.createVirtualDisplay("PatriciaCapture",
                    screenW, screenH, densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.getSurface(), null, workerHandler);
            usingProjection = true;
        } else if (!PatriciaAccessibilityService.isConnected()) {
            throw new IllegalStateException("Screen capture was not granted");
        }

        buildOverlays();
        sessionActive = true;

        // Engine.
        File binary = new File(getApplicationInfo().nativeLibraryDir, "libpatricia.so");
        if (!binary.exists()) {
            showEngineFailure("Patricia engine binary is missing. Install the arm64-v8a APK.");
            return;
        }
        PatriciaEngine.Listener listener = new PatriciaEngine.Listener() {
            @Override
            public void onReady(String name) {
                mainHandler.post(() -> {
                    if (gen != sessionGen || destroyed) return;
                    engineReady = true;
                    if (pendingEngineFen != null && currentPosition != null
                            && pendingEngineFen.equals(currentPosition.toFen())
                            && currentPosition.isWhiteToMove() == side.isWhite()) {
                        pendingEngineFen = null;
                        requestAnalysis(currentPosition, uiEpoch, null, null);
                    } else if (currentPosition == null) {
                        setPanelStatus("Engine ready · show the starting board", TONE_OK);
                    }
                });
            }

            @Override
            public void onError(String message) {
                mainHandler.post(() -> {
                    if (gen != sessionGen || destroyed) return;
                    engineReady = false;
                    showEngineFailure(message);
                });
            }

            @Override
            public void onResult(long requestId, List<PatriciaEngine.Line> lines,
                                 String bestMove, int depth) {
                mainHandler.post(() -> {
                    if (gen != sessionGen || destroyed) return;
                    handleEngineResult(requestId, lines, bestMove, depth);
                });
            }
        };
        engine = new PatriciaEngine(binary, listener, 2, 48, linesCount, 50);
        if (!engine.start()) {
            return;
        }
        workerHandler.postDelayed(tickRunnable, 80);
    }

    private void shutdownSession() {
        sessionActive = false;
        uiEpoch++;
        activeRequestId.incrementAndGet();
        pendingEngineFen = null;
        boardScreenRect = null;
        hasSuggestions = false;
        if (workerHandler != null) {
            workerHandler.removeCallbacksAndMessages(null);
            workerHandler = null;
        }
        if (workerThread != null) {
            workerThread.quitSafely();
            workerThread = null;
        }
        if (engine != null) {
            engine.close();
            engine = null;
        }
        if (virtualDisplay != null) {
            try {
                virtualDisplay.release();
            } catch (Exception ignored) {
            }
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (Exception ignored) {
            }
            imageReader = null;
        }
        if (mediaProjection != null) {
            try {
                if (projectionCallback != null) {
                    mediaProjection.unregisterCallback(projectionCallback);
                }
                mediaProjection.stop();
            } catch (Exception ignored) {
            }
            mediaProjection = null;
            projectionCallback = null;
        }
        usingProjection = false;
        if (arrowView != null) {
            try {
                windowManager.removeView(arrowView);
            } catch (Exception ignored) {
            }
            arrowView = null;
        }
        if (panel != null) {
            try {
                windowManager.removeView(panel);
            } catch (Exception ignored) {
            }
            panel = null;
        }
        synchronized (visionLock) {
            classifier = null;
            tracker = null;
            lastProjectionFrame = null;
        }
        engineReady = false;
        currentPosition = null;
    }

    private void showEngineFailure(String message) {
        setPanelTexts("Engine unavailable", message, TONE_ERROR, null);
        if (panel != null && panel.getVisibility() != View.VISIBLE) panel.setVisibility(View.VISIBLE);
        if (arrowView != null) arrowView.clearSuggestions();
        hasSuggestions = false;
    }

    // ---------------------------------------------------------------------
    // Window setup
    // ---------------------------------------------------------------------

    private void measureScreen() {
        Rect bounds = windowManager.getMaximumWindowMetrics().getBounds();
        screenW = bounds.width();
        screenH = bounds.height();
    }

    private int getStatusBarHeightPx() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 28);
    }

    private void buildOverlays() {
        arrowView = new ArrowOverlayView(this);
        arrowView.setWhiteAtBottom(side.isWhite());
        arrowParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        arrowParams.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= 30) {
            arrowParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= 28) {
            arrowParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        windowManager.addView(arrowView, arrowParams);

        Context themed = new ContextThemeWrapper(this, R.style.OverlayTheme);
        panel = LayoutInflater.from(themed).inflate(R.layout.floating_panel, null);
        panelParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        panelParams.gravity = Gravity.TOP | Gravity.START;
        panelParams.x = Ui.dp(this, 10);
        panelParams.y = statusBarHeight + Ui.dp(this, 8);
        windowManager.addView(panel, panelParams);

        panelHeader = panel.findViewById(R.id.panelHeader);
        panelBody = panel.findViewById(R.id.panelBody);
        tvStatus = panel.findViewById(R.id.tvStatus);
        tvHeadline = panel.findViewById(R.id.tvHeadline);
        tvHint = panel.findViewById(R.id.tvHint);
        btnCollapse = panel.findViewById(R.id.btnCollapse);
        btnWhite = panel.findViewById(R.id.btnWhite);
        btnBlack = panel.findViewById(R.id.btnBlack);
        moveRows[0] = panel.findViewById(R.id.moveRow1);
        moveRows[1] = panel.findViewById(R.id.moveRow2);
        moveRows[2] = panel.findViewById(R.id.moveRow3);
        moveTexts[0] = panel.findViewById(R.id.tvMove1);
        moveTexts[1] = panel.findViewById(R.id.tvMove2);
        moveTexts[2] = panel.findViewById(R.id.tvMove3);
        scoreTexts[0] = panel.findViewById(R.id.tvScore1);
        scoreTexts[1] = panel.findViewById(R.id.tvScore2);
        scoreTexts[2] = panel.findViewById(R.id.tvScore3);

        setupPanelInteractions();

        for (int i = 0; i < 3; i++) {
            moveRows[i].setVisibility(i < linesCount ? View.VISIBLE : View.GONE);
            scoreTexts[i].setText("");
        }
        updateSidePills();
        setPanelTexts("Starting engine…", "Waiting for Patricia 5.1", TONE_INFO, "Show the starting board in Lichess.");
        panel.post(this::updatePanelBounds);
    }

    private void setupPanelInteractions() {
        btnCollapse.setOnClickListener(v -> {
            panelCollapsed = !panelCollapsed;
            panelBody.setVisibility(panelCollapsed ? View.GONE : View.VISIBLE);
            ((TextView) btnCollapse).setText(panelCollapsed ? "+" : "–");
            panel.post(() -> {
                keepPanelOnScreen();
                updatePanelBounds();
            });
        });

        btnWhite.setOnClickListener(v -> switchSide(Side.WHITE));
        btnBlack.setOnClickListener(v -> switchSide(Side.BLACK));
        panel.findViewById(R.id.btnSync).setOnClickListener(v ->
                resetForCalibration("Show the starting board to recalibrate."));
        panel.findViewById(R.id.btnStop).setOnClickListener(v -> stopSelf());

        final float[] down = new float[4];
        panelHeader.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = event.getRawX();
                    down[1] = event.getRawY();
                    down[2] = panelParams.x;
                    down[3] = panelParams.y;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (panel == null) return true;
                    int maxX = Math.max(0, screenW - panel.getWidth());
                    int maxY = Math.max(statusBarHeight, screenH - panel.getHeight());
                    panelParams.x = clampInt(Math.round(down[2] + event.getRawX() - down[0]), 0, maxX);
                    panelParams.y = clampInt(Math.round(down[3] + event.getRawY() - down[1]),
                            statusBarHeight, maxY);
                    try {
                        windowManager.updateViewLayout(panel, panelParams);
                    } catch (Exception ignored) {
                    }
                    updatePanelBounds();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    panel.post(() -> {
                        keepPanelOnScreen();
                        updatePanelBounds();
                    });
                    return true;
                default:
                    return false;
            }
        });
    }

    private static int clampInt(int v, int lo, int hi) {
        if (hi < lo) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    private void keepPanelOnScreen() {
        if (panel == null || panelParams == null) return;
        int w = panel.getWidth();
        int h = panel.getHeight();
        if (w <= 0 || h <= 0) return;
        boolean changed = false;
        int maxX = Math.max(0, screenW - w);
        int maxY = Math.max(statusBarHeight, screenH - h - Ui.dp(this, 6));
        if (panelParams.x > maxX) {
            panelParams.x = maxX;
            changed = true;
        }
        if (panelParams.y < statusBarHeight) {
            panelParams.y = statusBarHeight;
            changed = true;
        }
        if (panelParams.y > maxY) {
            panelParams.y = maxY;
            changed = true;
        }
        if (changed) {
            try {
                windowManager.updateViewLayout(panel, panelParams);
            } catch (Exception ignored) {
            }
        }
        updatePanelBounds();
    }

    private void updatePanelBounds() {
        if (panel == null) return;
        int w = panel.getWidth();
        int h = panel.getHeight();
        if (w <= 0 || h <= 0) {
            panel.post(this::updatePanelBounds);
            return;
        }
        panelRectScreen = new Rect(panelParams.x, panelParams.y,
                panelParams.x + w, panelParams.y + h);
    }

    private void placePanelBelowBoard(int epoch) {
        if (epoch != uiEpoch || panel == null || boardScreenRect == null) return;
        int w = panel.getWidth();
        int h = panel.getHeight();
        if (w <= 0 || h <= 0) {
            panel.post(() -> placePanelBelowBoard(epoch));
            return;
        }
        RectF b = boardScreenRect;
        Rect current = new Rect(panelParams.x, panelParams.y, panelParams.x + w, panelParams.y + h);
        Rect board = new Rect(Math.round(b.left), Math.round(b.top),
                Math.round(b.right), Math.round(b.bottom));
        if (!Rect.intersects(current, board)) {
            updatePanelBounds();
            return;
        }
        int margin = Ui.dp(this, 10);
        int maxY = Math.max(statusBarHeight, screenH - h - Ui.dp(this, 8));
        int below = board.bottom + margin;
        int above = board.top - h - margin;
        int newY;
        if (below <= maxY) {
            newY = below;
        } else if (above >= statusBarHeight) {
            newY = above;
        } else {
            newY = maxY;
        }
        panelParams.y = clampInt(newY, statusBarHeight, Math.max(statusBarHeight, screenH - h));
        try {
            windowManager.updateViewLayout(panel, panelParams);
        } catch (Exception ignored) {
        }
        panel.post(() -> {
            keepPanelOnScreen();
            updatePanelBounds();
        });
    }

    private boolean shouldHidePanel() {
        RectF b = boardScreenRect;
        if (b == null) return false;
        Rect p = panelRectScreen;
        if (p == null || p.width() <= 0 || p.height() <= 0) return false;
        return b.left < p.right && b.right > p.left && b.top < p.bottom && b.bottom > p.top;
    }

    // ---------------------------------------------------------------------
    // Worker: capture and recognition
    // ---------------------------------------------------------------------

    private void captureFrame(int epoch) {
        if (usingProjection) {
            captureProjectionFrame(epoch);
            return;
        }
        PatriciaAccessibilityService service = PatriciaAccessibilityService.getInstance();
        if (service == null) {
            finishCapture(epoch, null,
                    PatriciaAccessibilityService.ERROR_NO_ACCESS, "Accessibility service is off");
            return;
        }
        service.captureScreen(command -> {
            Handler h = workerHandler;
            if (h != null) h.post(command);
        }, new PatriciaAccessibilityService.CaptureCallback() {
            @Override
            public void onCaptured(Bitmap bitmap) {
                Frame frame = null;
                try {
                    frame = bitmapToFrame(bitmap);
                } catch (Exception e) {
                    Log.w(TAG, "Frame conversion failed", e);
                } finally {
                    bitmap.recycle();
                }
                finishCapture(epoch, frame, 0, null);
            }

            @Override
            public void onFailed(int errorCode, String message) {
                finishCapture(epoch, null, errorCode, message);
            }
        });
    }

    private void finishCapture(int epoch, Frame frame, int errorCode, String errorMessage) {
        mainHandler.post(() -> {
            if (!sessionActive || destroyed) return;
            if (arrowView != null && arrowView.getVisibility() != View.VISIBLE) {
                arrowView.setVisibility(View.VISIBLE);
            }
            if (panel != null && panel.getVisibility() != View.VISIBLE) {
                panel.setVisibility(View.VISIBLE);
            }
        });

        long nextDelay = hasSuggestions ? CAPTURE_PERIOD_SLOW_MS : CAPTURE_PERIOD_FAST_MS;
        if (!usingProjection) {
            nextDelay = Math.max(nextDelay, ACCESSIBILITY_MIN_PERIOD_MS);
        }
        if (frame != null) {
            captureFailCount = 0;
            noAccessCount = 0;
            try {
                processFrame(frame, epoch);
            } catch (Exception e) {
                Log.e(TAG, "Frame processing failed", e);
            }
        } else if (errorCode == PatriciaAccessibilityService.ERROR_INTERVAL_SHORT) {
            nextDelay = 420;
        } else if (errorCode == PatriciaAccessibilityService.ERROR_NO_ACCESS) {
            noAccessCount++;
            nextDelay = 400;
            if (noAccessCount >= 6) {
                mainHandler.post(() -> {
                    if (epoch == uiEpoch && !destroyed) {
                        Toast.makeText(OverlayService.this,
                                "Accessibility service is off. Turn it on again to keep reading the board.",
                                Toast.LENGTH_LONG).show();
                        stopSelf();
                    }
                });
            }
        } else if (errorCode == 0) {
            // No frame was ready yet; try again soon.
        } else {
            captureFailCount++;
            Log.w(TAG, "Frame capture failed: " + errorMessage);
            if (captureFailCount == 3) {
                postStatus(epoch, "Screen read failed — keep Lichess on screen.", TONE_WARN);
            }
        }

        frameBusy = false;
        if (sessionActive && !destroyed && workerHandler != null) {
            workerHandler.postDelayed(tickRunnable, nextDelay);
        }
    }

    private static final class Frame {
        final int w;
        final int h;
        final int[] argb;

        Frame(int w, int h, int[] argb) {
            this.w = w;
            this.h = h;
            this.argb = argb;
        }
    }

    private Frame bitmapToFrame(Bitmap source) {
        int srcW = source.getWidth();
        int srcH = source.getHeight();
        if (srcW <= 0 || srcH <= 0) return null;
        Bitmap scaled = source;
        if (srcW != capW || srcH != capH) {
            scaled = Bitmap.createScaledBitmap(source, capW, capH, true);
        }
        int[] argb = new int[capW * capH];
        scaled.getPixels(argb, 0, capW, 0, 0, capW, capH);
        if (scaled != source) scaled.recycle();
        return new Frame(capW, capH, argb);
    }

    private void captureProjectionFrame(int epoch) {
        Frame frame = null;
        try {
            if (imageReader == null) {
                finishCapture(epoch, null, 0, "Screen capture is not ready");
                return;
            }
            Image image = imageReader.acquireLatestImage();
            if (image != null) {
                try {
                    Frame fresh = imageToScaledFrame(image);
                    if (fresh != null) {
                        lastProjectionFrame = fresh;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Frame conversion failed", e);
                } finally {
                    image.close();
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Frame capture failed", e);
        }
        // A mirrored display only sends frames when the screen changes. On a
        // still screen, read the last clean frame again so the board is still
        // recognised.
        frame = lastProjectionFrame;
        finishCapture(epoch, frame, 0, null);
    }

    /**
     * Reads one RGBA projection image and scales it down to the capture size
     * in one pass. It reads the plane buffer directly, so no full-size bitmap
     * is allocated for each frame.
     */
    private Frame imageToScaledFrame(Image image) {
        int w = image.getWidth();
        int h = image.getHeight();
        if (w <= 0 || h <= 0) return null;
        Image.Plane plane = image.getPlanes()[0];
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        if (pixelStride != 4) return null;
        ByteBuffer buffer = plane.getBuffer();
        int limit = buffer.limit();
        if (limit < w * 4) return null;
        int srcRowBytes = w * 4;
        // The last row can be shorter than rowStride (no trailing padding).
        long fullSize = (long) rowStride * h;
        int maxRowStart = (int) Math.min((long) rowStride * (h - 1), limit - srcRowBytes);
        if (maxRowStart < 0) return null;

        int outW = Math.min(capW, w);
        int outH = Math.min(capH, h);
        if (fullSize <= limit && outW == w && outH == h && pixelStride == 4) {
            // No scaling needed.
            int[] argb = new int[w * h];
            for (int y = 0; y < h; y++) {
                int rowStart = y * rowStride;
                int base = y * w;
                for (int x = 0; x < w; x++) {
                    int off = rowStart + x * 4;
                    int r = buffer.get(off) & 0xFF;
                    int g = buffer.get(off + 1) & 0xFF;
                    int b = buffer.get(off + 2) & 0xFF;
                    argb[base + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
            return new Frame(w, h, argb);
        }

        int[] bx0 = new int[outW];
        int[] bx1 = new int[outW];
        float[] wxs = new float[outW];
        for (int x = 0; x < outW; x++) {
            float sx = (x + 0.5f) * w / outW - 0.5f;
            if (sx < 0f) sx = 0f;
            if (sx > w - 1) sx = w - 1;
            int x0 = (int) sx;
            int x1 = Math.min(w - 1, x0 + 1);
            bx0[x] = (int) Math.min((long) x0 * 4, srcRowBytes - 4);
            bx1[x] = (int) Math.min((long) x1 * 4, srcRowBytes - 4);
            wxs[x] = sx - x0;
        }

        int[] argb = new int[outW * outH];
        for (int y = 0; y < outH; y++) {
            float sy = (y + 0.5f) * h / outH - 0.5f;
            if (sy < 0f) sy = 0f;
            if (sy > h - 1) sy = h - 1;
            int y0 = (int) sy;
            int y1 = Math.min(h - 1, y0 + 1);
            float wy = sy - y0;
            int row0 = (int) Math.min((long) y0 * rowStride, maxRowStart);
            int row1 = (int) Math.min((long) y1 * rowStride, maxRowStart);
            float w0y = 1f - wy;
            float w1y = wy;
            int outBase = y * outW;
            for (int x = 0; x < outW; x++) {
                float wx = wxs[x];
                int o00 = row0 + bx0[x];
                int o10 = row0 + bx1[x];
                int o01 = row1 + bx0[x];
                int o11 = row1 + bx1[x];
                float w00 = (1f - wx) * w0y;
                float w10 = wx * w0y;
                float w01 = (1f - wx) * w1y;
                float w11 = wx * w1y;
                int r = (int) ((buffer.get(o00) & 0xFF) * w00
                        + (buffer.get(o10) & 0xFF) * w10
                        + (buffer.get(o01) & 0xFF) * w01
                        + (buffer.get(o11) & 0xFF) * w11 + 0.5f);
                int g = (int) ((buffer.get(o00 + 1) & 0xFF) * w00
                        + (buffer.get(o10 + 1) & 0xFF) * w10
                        + (buffer.get(o01 + 1) & 0xFF) * w01
                        + (buffer.get(o11 + 1) & 0xFF) * w11 + 0.5f);
                int b = (int) ((buffer.get(o00 + 2) & 0xFF) * w00
                        + (buffer.get(o10 + 2) & 0xFF) * w10
                        + (buffer.get(o01 + 2) & 0xFF) * w01
                        + (buffer.get(o11 + 2) & 0xFF) * w11 + 0.5f);
                if (r > 255) r = 255;
                if (g > 255) g = 255;
                if (b > 255) b = 255;
                argb[outBase + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        return new Frame(outW, outH, argb);
    }

    private void processFrame(Frame f, int epoch) {
        synchronized (visionLock) {
            if (!sessionActive || destroyed || epoch != uiEpoch) return;
            BoardDetector.Board board = BoardDetector.locate(f.argb, f.w, f.h);
            if (board == null) {
                lostCount++;
                if (lostCount == 2) {
                    boardScreenRect = null;
                    if (!hasSuggestions) {
                        postStatus(epoch, "Board not found — open Lichess.", TONE_WARN);
                    }
                    if (arrowView != null) {
                        mainHandler.post(() -> {
                            if (epoch == uiEpoch && arrowView != null) arrowView.clearSuggestions();
                        });
                    }
                }
                return;
            }
            lostCount = 0;

            float sx = screenW / (float) f.w;
            float sy = screenH / (float) f.h;
            final RectF sb = new RectF(
                    board.left * sx, board.top * sy,
                    (board.left + board.side) * sx, (board.top + board.side) * sy);
            boardScreenRect = sb;

            if (!autoPlaced || shouldHidePanel()) {
                autoPlaced = true;
                mainHandler.post(() -> placePanelBelowBoard(epoch));
            }
            mainHandler.post(() -> {
                if (epoch == uiEpoch && arrowView != null) {
                    arrowView.setBoard(sb, side.isWhite());
                }
            });

            Side localSide = side;
            if (classifier == null) {
                PieceClassifier.Calibration cal = PieceClassifier.calibrate(
                        f.argb, f.w, f.h, board, localSide.isWhite());
                if (cal.classifier == null) {
                    String msg = cal.error == null ? "Show the starting position." : cal.error;
                    if (!msg.equals(lastCalibrationMessage)) {
                        lastCalibrationMessage = msg;
                        postStatus(epoch, msg, TONE_WARN);
                    }
                    return;
                }
                lastCalibrationMessage = "";
                classifier = cal.classifier;
                tracker = new GameTracker(ChessPosition.start());
                currentPosition = tracker.current();
                rejectCount = 0;
                final ChessPosition pos = currentPosition;
                mainHandler.post(() -> {
                    if (epoch == uiEpoch) {
                        handlePositionChange(pos, null, "Calibrated · you play " + side.label(), epoch);
                    }
                });
                return;
            }

            char[] observed = classifier.classify(f.argb, f.w, f.h, board);
            GameTracker.Outcome out = tracker.observe(observed);
            currentPosition = out.position;
            switch (out.kind) {
                case SAME:
                    rejectCount = 0;
                    break;
                case PENDING:
                    mainHandler.post(() -> {
                        if (epoch == uiEpoch && !hasSuggestions) {
                            setPanelStatus("Reading move…", TONE_INFO);
                        }
                    });
                    break;
                case REJECTED:
                    rejectCount++;
                    if (rejectCount >= 2) {
                        mainHandler.post(() -> {
                            if (epoch == uiEpoch && !hasSuggestions) {
                                setPanelStatus("Position unclear — tap Sync and show the starting board.", TONE_WARN);
                            }
                        });
                    }
                    break;
                case RESTORED:
                case ADVANCED:
                    rejectCount = 0;
                    final ChessPosition pos = out.position;
                    final String san = out.san;
                    mainHandler.post(() -> {
                        if (epoch == uiEpoch) {
                            handlePositionChange(pos, san, null, epoch);
                        }
                    });
                    break;
            }
        }
    }

    // ---------------------------------------------------------------------
    // Main thread: panel state and engine requests
    // ---------------------------------------------------------------------

    private void postStatus(int epoch, String text, int tone) {
        mainHandler.post(() -> {
            if (epoch == uiEpoch) setPanelStatus(text, tone);
        });
    }

    private void setPanelStatus(String text, int tone) {
        if (tvStatus == null) return;
        tvStatus.setText(text);
        tvStatus.setTextColor(tone);
    }

    private void setPanelTexts(String headline, String hint, int tone, String status) {
        if (tvHeadline == null) return;
        tvHeadline.setText(headline);
        tvHeadline.setTextColor(0xFFF8FAFC);
        if (hint != null) tvHint.setText(hint);
        if (status != null) setPanelStatus(status, tone);
    }

    private void handlePositionChange(ChessPosition pos, String san, String note, int epoch) {
        if (epoch != uiEpoch || destroyed) return;
        currentPosition = pos;
        activeRequestId.incrementAndGet();
        pendingEngineFen = null;
        if (engine != null) engine.cancel();
        if (arrowView != null) arrowView.clearSuggestions();
        hasSuggestions = false;

        boolean userTurn = pos.isWhiteToMove() == side.isWhite();
        if (userTurn) {
            requestAnalysis(pos, epoch, san, note);
        } else {
            showWaiting(pos, san, note);
        }
    }

    private void requestAnalysis(ChessPosition pos, int epoch, String lastSan, String note) {
        if (epoch != uiEpoch || destroyed) return;
        if (arrowView != null) arrowView.clearSuggestions();
        hasSuggestions = false;

        tvHeadline.setText("Thinking…");
        tvHeadline.setTextColor(0xFFF8FAFC);
        for (int i = 0; i < 3; i++) {
            moveTexts[i].setText("—");
            scoreTexts[i].setText("");
        }
        if (lastSan != null) {
            tvHint.setText("Last move: " + lastSan);
        } else if (note != null) {
            tvHint.setText(note);
        }
        setPanelStatus("Your move · " + side.label(), TONE_OK);
        panelBody.setVisibility(panelCollapsed ? View.GONE : View.VISIBLE);

        if (engine == null || !engine.isReady()) {
            pendingEngineFen = pos.toFen();
            setPanelStatus("Starting Patricia 5.1…", TONE_INFO);
            return;
        }
        pendingEngineFen = null;
        long id = activeRequestId.incrementAndGet();
        engine.analyze(id, pos.toFen(), thinkMs);
    }

    private void showWaiting(ChessPosition pos, String lastSan, String note) {
        activeRequestId.incrementAndGet();
        if (engine != null) engine.cancel();
        hasSuggestions = false;
        if (arrowView != null) arrowView.clearSuggestions();

        String headline;
        if (lastSan != null) {
            headline = "Opponent played " + lastSan;
        } else if (pos.inCheck(pos.isWhiteToMove())) {
            headline = "You are in check";
        } else {
            headline = "Opponent's turn";
        }
        tvHeadline.setText(headline);
        tvHeadline.setTextColor(0xFFF8FAFC);
        for (int i = 0; i < 3; i++) {
            moveTexts[i].setText("—");
            scoreTexts[i].setText("");
        }
        tvHint.setText(note != null ? note : "Arrows come back on your turn.");
        setPanelStatus("Waiting for " + side.other().label() + "…", TONE_INFO);
    }

    private void handleEngineResult(long requestId, List<PatriciaEngine.Line> lines,
                                    String bestMove, int depth) {
        if (requestId != activeRequestId.get() || destroyed) return;
        ChessPosition pos = currentPosition;
        if (pos == null || pos.isWhiteToMove() != side.isWhite() || engine == null) return;

        List<ArrowOverlayView.Suggestion> arrows = new ArrayList<>();
        List<String> sans = new ArrayList<>();
        List<String> scores = new ArrayList<>();
        for (PatriciaEngine.Line line : lines) {
            if (arrows.size() >= linesCount) break;
            com.patricia.overlay.chess.Move move = pos.parseUci(line.move);
            if (move == null) continue;
            int idx = arrows.size();
            arrows.add(new ArrowOverlayView.Suggestion(move.from, move.to, idx));
            sans.add(pos.toSan(move));
            scores.add(line.scoreText());
        }

        if (arrows.isEmpty()) {
            hasSuggestions = false;
            if (arrowView != null) arrowView.clearSuggestions();
            boolean check = pos.inCheck(pos.isWhiteToMove());
            String title = check ? "Checkmate" : "Stalemate";
            tvHeadline.setText(title);
            tvHeadline.setTextColor(check ? 0xFFF87171 : 0xFF93C5FD);
            for (int i = 0; i < 3; i++) {
                moveTexts[i].setText("—");
                scoreTexts[i].setText("");
            }
            tvHint.setText(check ? "No legal moves in this position." : "Draw by stalemate.");
            setPanelStatus("Game over", TONE_WARN);
            return;
        }

        hasSuggestions = true;
        arrowView.setWhiteAtBottom(side.isWhite());
        arrowView.setSuggestions(arrows);

        tvHeadline.setText("Best: " + sans.get(0));
        tvHeadline.setTextColor(0xFFF8FAFC);
        for (int i = 0; i < 3; i++) {
            if (i < sans.size()) {
                moveTexts[i].setText(sans.get(i));
                scoreTexts[i].setText(scores.get(i));
            } else {
                moveTexts[i].setText("—");
                scoreTexts[i].setText("");
            }
        }
        tvHint.setText("Arrows show Patricia's top " + sans.size()
                + (sans.size() == 1 ? " move." : " moves."));
        setPanelStatus("Your move · depth " + depth, TONE_OK);
    }

    private void resetForCalibration(String message) {
        uiEpoch++;
        autoPlaced = false;
        probeCounter = 0;
        boardScreenRect = null;
        activeRequestId.incrementAndGet();
        pendingEngineFen = null;
        if (engine != null) engine.cancel();
        if (arrowView != null) {
            arrowView.clearSuggestions();
            arrowView.setWhiteAtBottom(side.isWhite());
        }
        hasSuggestions = false;
        currentPosition = null;
        synchronized (visionLock) {
            classifier = null;
            tracker = null;
            rejectCount = 0;
            lostCount = 0;
            captureFailCount = 0;
            noAccessCount = 0;
            lastCalibrationMessage = "";
        }
        tvHeadline.setText("Show starting position");
        tvHeadline.setTextColor(0xFFF8FAFC);
        for (int i = 0; i < 3; i++) {
            moveTexts[i].setText("—");
            scoreTexts[i].setText("");
        }
        tvHint.setText("Open Lichess with your colour at the bottom.");
        setPanelStatus(message, TONE_WARN);
        updateSidePills();
    }

    private void switchSide(Side newSide) {
        if (side == newSide) return;
        side = newSide;
        Prefs.setSide(this, newSide);
        resetForCalibration("Now playing " + newSide.label()
                + " — show the starting board.");
    }

    private void updateSidePills() {
        if (btnWhite == null || btnBlack == null) return;
        boolean white = side.isWhite();
        btnWhite.setBackground(Ui.pill(white, this));
        btnBlack.setBackground(Ui.pill(!white, this));
        Ui.setTextColorForPill(btnWhite, white);
        Ui.setTextColorForPill(btnBlack, !white);
        if (arrowView != null) arrowView.setWhiteAtBottom(white);
    }
}
