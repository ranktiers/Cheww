package com.patricia.overlay.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/** Decorative hero panel: a small board with a glowing move arrow. */
public final class BoardHeroView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();

    public BoardHeroView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = (int) dp(188);
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float pad = dp(2);

        rect.set(pad, pad, w - pad, h - pad);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new android.graphics.LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                new int[]{0xFF13263F, 0xFF0C1829}, null, android.graphics.Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, dp(26), dp(26), paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1.2f));
        paint.setColor(0xFF2B4568);
        canvas.drawRoundRect(rect, dp(26), dp(26), paint);

        float boardSize = Math.min(h - dp(30), w * 0.44f);
        float bx = w - boardSize - dp(17);
        float by = (h - boardSize) / 2f;
        float cell = boardSize / 8f;
        RectF boardRect = new RectF(bx, by, bx + boardSize, by + boardSize);

        canvas.save();
        clip.reset();
        clip.addRoundRect(boardRect, dp(12), dp(12), Path.Direction.CW);
        canvas.clipPath(clip);
        paint.setStyle(Paint.Style.FILL);
        for (int r = 0; r < 8; r++) {
            for (int c = 0; c < 8; c++) {
                paint.setColor(((r + c) & 1) == 0 ? 0xFFE5D8C1 : 0xFF507E70);
                canvas.drawRect(bx + c * cell, by + r * cell,
                        bx + (c + 1) * cell + 0.5f, by + (r + 1) * cell + 0.5f, paint);
            }
        }

        // A small composed position.
        char[][] pieces = new char[8][8];
        pieces[0][6] = 'k';
        pieces[2][2] = 'n';
        pieces[3][3] = 'p';
        pieces[4][4] = 'P';
        pieces[5][5] = 'N';
        pieces[7][6] = 'K';
        pieces[7][3] = 'Q';
        paint.setTypeface(Typeface.create(Typeface.SERIF, Typeface.NORMAL));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(cell * 0.80f);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baselineShift = -(fm.ascent + fm.descent) / 2f;
        for (int r = 0; r < 8; r++) {
            for (int c = 0; c < 8; c++) {
                char p = pieces[r][c];
                if (p == 0) continue;
                String glyph;
                int color;
                switch (p) {
                    case 'K': glyph = "\u2654"; color = 0xFFFFFFFF; break;
                    case 'Q': glyph = "\u2655"; color = 0xFFFFFFFF; break;
                    case 'N': glyph = "\u2658"; color = 0xFFFFFFFF; break;
                    case 'P': glyph = "\u2659"; color = 0xFFFFFFFF; break;
                    case 'k': glyph = "\u265A"; color = 0xFF101827; break;
                    case 'n': glyph = "\u265E"; color = 0xFF101827; break;
                    default: glyph = "\u265F"; color = 0xFF101827; break;
                }
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(color);
                canvas.drawText(glyph, bx + (c + 0.5f) * cell,
                        by + (r + 0.5f) * cell + baselineShift, paint);
            }
        }

        // Knight f3 -> g5.
        float ax = bx + 5.5f * cell;
        float ay = by + 5.5f * cell;
        float cx = bx + 6.5f * cell;
        float cy = by + 3.5f * cell;
        drawBoardArrow(canvas, ax, ay, cx, cy, cell);
        canvas.restore();

        // Border around the miniature board.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1.4f));
        paint.setColor(0x66FFFFFF);
        canvas.drawRoundRect(boardRect, dp(12), dp(12), paint);

        // Left-side copy.
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setTextSize(sp(9));
        paint.setColor(0xFF5EEAD4);
        paint.setLetterSpacing(0.12f);
        canvas.drawText("ANDROID OVERLAY", dp(22), dp(38), paint);

        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        paint.setLetterSpacing(0f);
        paint.setTextSize(sp(21));
        paint.setColor(0xFFF8FAFC);
        canvas.drawText("Patricia 5.1", dp(22), dp(68), paint);

        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        paint.setTextSize(sp(11.5f));
        paint.setColor(0xFF9FB0C8);
        canvas.drawText("Top moves for your", dp(22), dp(92), paint);
        canvas.drawText("Lichess game.", dp(22), dp(109), paint);

        // Legend dots.
        int[] colors = {0xFF22C55E, 0xFFF59E0B, 0xFF3B82F6};
        float lx = dp(22);
        float ly = dp(144);
        paint.setTextSize(sp(9.5f));
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        for (int i = 0; i < 3; i++) {
            paint.setColor(colors[i]);
            canvas.drawCircle(lx + dp(5), ly - dp(3.2f), dp(4.6f), paint);
            paint.setColor(0xFFD7E2F2);
            String label = String.valueOf(i + 1);
            canvas.drawText(label, lx + dp(14), ly, paint);
            lx += dp(25);
        }
        paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        paint.setColor(0xFF7F92AD);
        paint.setTextSize(sp(9.5f));
        canvas.drawText("Arrows appear on your turn", dp(22), dp(167), paint);
    }

    private void drawBoardArrow(Canvas canvas, float sx, float sy, float tx, float ty, float cell) {
        float dx = tx - sx;
        float dy = ty - sy;
        float len = (float) Math.hypot(dx, dy);
        float ux = dx / len, uy = dy / len;
        float px = -uy, py = ux;
        float startTrim = cell * 0.34f;
        float endTrim = cell * 0.20f;
        float headLen = cell * 0.34f;
        float headHalf = cell * 0.20f;
        float x1 = sx + ux * startTrim, y1 = sy + uy * startTrim;
        float tipX = tx - ux * endTrim, tipY = ty - uy * endTrim;
        float baseX = tipX - ux * headLen, baseY = tipY - uy * headLen;

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(cell * 0.22f);
        paint.setColor(0x66000000);
        canvas.drawLine(x1, y1, baseX + ux * headLen * 0.2f, baseY + uy * headLen * 0.2f, paint);

        paint.setColor(0xFF22C55E);
        paint.setStrokeWidth(cell * 0.15f);
        canvas.drawLine(x1, y1, baseX + ux * headLen * 0.2f, baseY + uy * headLen * 0.2f, paint);

        Path p = new Path();
        p.moveTo(tipX, tipY);
        p.lineTo(baseX - px * headHalf, baseY - py * headHalf);
        p.lineTo(baseX + px * headHalf, baseY + py * headHalf);
        p.close();
        paint.setStyle(Paint.Style.FILL);
        canvas.drawPath(p, paint);
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }
}
