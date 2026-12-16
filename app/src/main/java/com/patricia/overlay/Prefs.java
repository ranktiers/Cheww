package com.patricia.overlay;

import android.content.Context;
import android.content.SharedPreferences;

import com.patricia.overlay.chess.Side;

/** App settings stored in SharedPreferences. */
public final class Prefs {

    private static final String FILE = "patricia_overlay";
    private static final String KEY_SIDE = "side";
    private static final String KEY_THINK_MS = "think_ms";
    private static final String KEY_LINES = "lines";
    private static final String KEY_RUNNING = "running";
    private static final String KEY_NOTIF_ASKED = "notif_asked";

    private Prefs() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static Side getSide(Context context) {
        return Side.fromPref(prefs(context).getString(KEY_SIDE, "white"));
    }

    public static void setSide(Context context, Side side) {
        prefs(context).edit().putString(KEY_SIDE, side.isWhite() ? "white" : "black").apply();
    }

    public static int getThinkMs(Context context) {
        return prefs(context).getInt(KEY_THINK_MS, 1800);
    }

    public static void setThinkMs(Context context, int ms) {
        prefs(context).edit().putInt(KEY_THINK_MS, ms).apply();
    }

    public static int getLines(Context context) {
        return prefs(context).getInt(KEY_LINES, 3);
    }

    public static void setLines(Context context, int lines) {
        prefs(context).edit().putInt(KEY_LINES, lines).apply();
    }

    public static boolean isRunning(Context context) {
        return prefs(context).getBoolean(KEY_RUNNING, false);
    }

    public static void setRunning(Context context, boolean running) {
        prefs(context).edit().putBoolean(KEY_RUNNING, running).apply();
    }

    public static boolean wasNotificationAsked(Context context) {
        return prefs(context).getBoolean(KEY_NOTIF_ASKED, false);
    }

    public static void setNotificationAsked(Context context) {
        prefs(context).edit().putBoolean(KEY_NOTIF_ASKED, true).apply();
    }
}
