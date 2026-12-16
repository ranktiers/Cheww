package com.patricia.overlay.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** Full-screen, non-touchable layer that draws move arrows over the board. */
public final class ArrowOverlayView extends View {

    public static final int[] COLORS = {0xFF22C55E, 0xFFF59E0B, 0xFF3B82F6};

    public static final class Suggestion {
        public final int from;
        public final int to;
        public final int index;

        public Suggestion(int from, int to, int index) {
            this.from = from;
            this.to = to;
            this.index = index;
        }
    }

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    private RectF board;
    private boolean whiteAtBottom = true;
    private final List<Suggestion> suggestions = new ArrayList<>();

    public ArrowOverlayView(Context context) {
        super(context);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeCap(Paint.Cap.ROUND);
        outlinePaint.setStrokeJoin(Paint.Join.ROUND);
        outlinePaint.setColor(0x99000000);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    }

    public void setBoard(RectF rect, boolean whiteAtBottom) {
        if (rect == null) {
            this.board = null;
        } else {
            this.board = new RectF(rect);
        }
        this.whiteAtBottom = whiteAtBottom;
        invalidate();
    }

    public void setWhiteAtBottom(boolean whiteAtBottom) {
        this.whiteAtBottom = whiteAtBottom;
        invalidate();
    }

    public void setSuggestions(List<Suggestion> list) {
        suggestions.clear();
        if (list != null) suggestions.addAll(list);
        invalidate();
    }

    public void clearSuggestions() {
        if (!suggestions.isEmpty()) {
            suggestions.clear();
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (board == null || suggestions.isEmpty()) return;

        float cellW = board.width() / 8f;
        float cellH = board.height() / 8f;
        float cell = Math.min(cellW, cellH);
        if (cell <= 2f) return;

        // Draw lower-ranked moves first so the best move stays on top.
        for (int i = suggestions.size() - 1; i >= 0; i--) {
            Suggestion s = suggestions.get(i);
            drawArrow(canvas, s, cellW, cellH, cell);
        }
    }

    private void drawArrow(Canvas canvas, Suggestion s, float cellW, float cellH, float cell) {
        PointF a = centerOf(s.from, cellW, cellH);
        PointF b = centerOf(s.to, cellW, cellH);
        float dx = b.x - a.x;
        float dy = b.y - a.y;
        float len = (float) Math.hypot(dx, dy);
        if (len < 1f) return;
        float ux = dx / len;
        float uy = dy / len;
        float px = -uy;
        float py = ux;

        float startTrim = cell * 0.34f;
        float endTrim = cell * 0.22f;
        float headLen = cell * 0.34f;
        float headHalf = cell * 0.19f;
        float shaftWidth = cell * 0.145f;

        float tipX = b.x - ux * endTrim;
        float tipY = b.y - uy * endTrim;
        float baseX = tipX - ux * headLen;
        float baseY = tipY - uy * headLen;
        float sx = a.x + ux * startTrim;
        float sy = a.y + uy * startTrim;

        int color = COLORS[s.index % COLORS.length];

        // Soft dark outline for contrast on any board theme.
        outlinePaint.setStrokeWidth(shaftWidth + cell * 0.065f);
        canvas.drawLine(sx, sy, baseX + ux * headLen * 0.2f, baseY + uy * headLen * 0.2f, outlinePaint);
        path.reset();
        path.moveTo(tipX + ux * cell * 0.035f, tipY + uy * cell * 0.035f);
        path.lineTo(baseX - px * (headHalf + cell * 0.04f), baseY - py * (headHalf + cell * 0.04f));
        path.lineTo(baseX + px * (headHalf + cell * 0.04f), baseY + py * (headHalf + cell * 0.04f));
        path.close();
        outlinePaint.setStyle(Paint.Style.FILL);
        canvas.drawPath(path, outlinePaint);
        outlinePaint.setStyle(Paint.Style.STROKE);

        // Coloured arrow.
        fillPaint.setColor(color);
        fillPaint.setAlpha(240);
        fillPaint.setStyle(Paint.Style.STROKE);
        fillPaint.setStrokeCap(Paint.Cap.ROUND);
        fillPaint.setStrokeWidth(shaftWidth);
        canvas.drawLine(sx, sy, baseX + ux * headLen * 0.25f, baseY + uy * headLen * 0.25f, fillPaint);

        path.reset();
        path.moveTo(tipX, tipY);
        path.lineTo(baseX - px * headHalf, baseY - py * headHalf);
        path.lineTo(baseX + px * headHalf, baseY + py * headHalf);
        path.close();
        fillPaint.setStyle(Paint.Style.FILL);
        canvas.drawPath(path, fillPaint);

        // Number badge linking the arrow to the move list.
        float t = 0.46f;
        float bx = a.x + (b.x - a.x) * t;
        float by = a.y + (b.y - a.y) * t;
        float badgeR = cell * 0.135f;
        fillPaint.setColor(color);
        fillPaint.setAlpha(255);
        canvas.drawCircle(bx, by, badgeR, fillPaint);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(Math.max(1.5f, cell * 0.025f));
        outlinePaint.setColor(0xE6FFFFFF);
        canvas.drawCircle(bx, by, badgeR, outlinePaint);
        textPaint.setColor(0xFF08130F);
        textPaint.setTextSize(cell * 0.19f);
        textPaint.setFakeBoldText(true);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = by - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(String.valueOf(s.index + 1), bx, baseline, textPaint);
    }

    private PointF centerOf(int index, float cellW, float cellH) {
        int canonicalRow = index >> 3;
        int canonicalCol = index & 7;
        int vr = whiteAtBottom ? canonicalRow : 7 - canonicalRow;
        int vc = whiteAtBottom ? canonicalCol : 7 - canonicalCol;
        float x = board.left + (vc + 0.5f) * cellW;
        float y = board.top + (vr + 0.5f) * cellH;
        return new PointF(x, y);
    }
}
