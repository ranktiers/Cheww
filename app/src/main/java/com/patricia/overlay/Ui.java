package com.patricia.overlay;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;

/** Small view helpers shared by the activity and the overlay service. */
public final class Ui {

    private Ui() {
    }

    public static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable rounded(int fill, float radiusDp, Integer stroke,
                                           float strokeDp, Context context) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(dp(context, radiusDp));
        if (stroke != null) {
            d.setStroke(Math.max(1, dp(context, strokeDp)), stroke);
        }
        return d;
    }

    public static GradientDrawable pill(boolean selected, Context context) {
        if (selected) {
            return rounded(0xFF34D399, 11f, null, 0, context);
        }
        return rounded(0xFF1A2942, 11f, 0xFF344A6B, 1f, context);
    }

    public static GradientDrawable gradient(int start, int end, float radiusDp, Context context) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{start, end});
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(context, radiusDp));
        return d;
    }

    public static void setTextColorForPill(View view, boolean selected) {
        if (view instanceof android.widget.TextView) {
            ((android.widget.TextView) view).setTextColor(selected ? 0xFF062019 : 0xFFDCE6F5);
        }
    }

    public static int blend(int color, float alpha) {
        int a = Math.round(Color.alpha(color) * alpha);
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }
}
