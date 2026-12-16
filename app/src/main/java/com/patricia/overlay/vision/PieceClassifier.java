package com.patricia.overlay.vision;

import com.patricia.overlay.chess.ChessPosition;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Learns the pieces of the user's board theme from the starting position and
 * classifies every later frame with template matching.
 *
 * Each square is reduced to a 24x24 luminance patch. The patch is centred
 * (mean removed) and normalised, so it works on light and dark squares, board
 * highlights, and different piece themes. Empty squares have a flat patch.
 */
public final class PieceClassifier {

    public static final int FEAT = 24;
    private static final int COUNT = FEAT * FEAT;
    private static final float SAMPLE_HALF = 0.38f;
    // The board detector can be off by a pixel or two. Each square is matched
    // at a small pixel grid of offsets so the result does not depend on that
    // error. Thin piece outlines make a one-pixel shift matter, even on small
    // boards, so the grid step is one pixel at a 54 px cell.
    private static final float SHIFT_FRACTION = 0.02f;
    private static final int SHIFT_STEPS = 2;
    private static final float CONFIDENT_DOT = 0.80f;

    public static final class Calibration {
        public final PieceClassifier classifier;
        public final String error;

        private Calibration(PieceClassifier classifier, String error) {
            this.classifier = classifier;
            this.error = error;
        }
    }

    private static final class Sample {
        final float[] lum = new float[COUNT];
        float mean;
        float variance;
    }

    private final boolean whiteAtBottom;
    private final float varianceThreshold;
    private final char[] prototypes;
    private final float[][] prototypeVectors;

    private PieceClassifier(boolean whiteAtBottom, float varianceThreshold,
                            char[] prototypes, float[][] prototypeVectors) {
        this.whiteAtBottom = whiteAtBottom;
        this.varianceThreshold = varianceThreshold;
        this.prototypes = prototypes;
        this.prototypeVectors = prototypeVectors;
    }

    public static int toCanonical(int visualRow, int visualCol, boolean whiteAtBottom) {
        return whiteAtBottom
                ? visualRow * 8 + visualCol
                : (7 - visualRow) * 8 + (7 - visualCol);
    }

    /**
     * Builds a classifier from a frame that shows the standard starting setup.
     */
    public static Calibration calibrate(int[] argb, int width, int height,
                                        BoardDetector.Board board, boolean whiteAtBottom) {
        if (board == null) return new Calibration(null, "Board not found.");
        Sample[] samples = new Sample[64];
        for (int r = 0; r < 8; r++) {
            for (int c = 0; c < 8; c++) {
                samples[r * 8 + c] = sampleSquare(argb, width, height, board, r, c, 0f, 0f);
            }
        }

        float maxEmpty = 0f;
        float minOccupied = Float.MAX_VALUE;
        for (int r = 0; r < 8; r++) {
            for (int c = 0; c < 8; c++) {
                Sample s = samples[r * 8 + c];
                boolean middle = r >= 2 && r <= 5;
                if (middle) {
                    if (s.variance > maxEmpty) maxEmpty = s.variance;
                } else if (s.variance < minOccupied) {
                    minOccupied = s.variance;
                }
            }
        }

        if (minOccupied < 0.0015f || minOccupied < maxEmpty * 2.0f + 0.0006f) {
            return new Calibration(null,
                    "Show the starting position with all 32 pieces in place.");
        }

        // The two outer rows hold the same mix of light and dark squares, so a
        // plain brightness comparison tells white pieces from black pieces.
        double topMean = 0, bottomMean = 0;
        for (int c = 0; c < 8; c++) {
            topMean += samples[c].mean + samples[8 + c].mean;
            bottomMean += samples[48 + c].mean + samples[56 + c].mean;
        }
        topMean /= 16.0;
        bottomMean /= 16.0;
        double brightnessDiff = bottomMean - topMean;
        boolean orientationOk = whiteAtBottom
                ? brightnessDiff > 0.05
                : brightnessDiff < -0.05;
        if (!orientationOk) {
            return new Calibration(null,
                    "Flip the board so " + (whiteAtBottom ? "White" : "Black")
                            + " is at the bottom, then tap Sync.");
        }

        float threshold = Math.max(maxEmpty * 2.2f + 0.0006f,
                Math.min(minOccupied * 0.35f, maxEmpty * 4f + 0.003f));
        threshold = Math.min(threshold, minOccupied * 0.65f);

        char[] start = ChessPosition.start().grid();
        Map<Character, float[]> sums = new LinkedHashMap<>();
        Map<Character, Integer> counts = new LinkedHashMap<>();
        for (int vr = 0; vr < 8; vr++) {
            for (int vc = 0; vc < 8; vc++) {
                int canonical = toCanonical(vr, vc, whiteAtBottom);
                char label = start[canonical];
                if (label == '.') continue;
                float[] unit = unitVector(samples[vr * 8 + vc].lum);
                float[] sum = sums.get(label);
                if (sum == null) {
                    sum = new float[COUNT];
                    sums.put(label, sum);
                    counts.put(label, 0);
                }
                for (int i = 0; i < COUNT; i++) sum[i] += unit[i];
                counts.put(label, counts.get(label) + 1);
            }
        }
        if (sums.size() < 12) {
            return new Calibration(null, "Could not read all pieces. Tap Sync and try again.");
        }

        char[] protoChars = new char[sums.size()];
        float[][] protoVecs = new float[sums.size()][];
        int p = 0;
        for (Map.Entry<Character, float[]> e : sums.entrySet()) {
            protoChars[p] = e.getKey();
            protoVecs[p] = normalize(e.getValue());
            p++;
        }

        PieceClassifier classifier = new PieceClassifier(
                whiteAtBottom, threshold, protoChars, protoVecs);
        return new Calibration(classifier, null);
    }

    /**
     * Reads the current position. Returns 64 characters in FEN order
     * (index 0 = a8, 63 = h1).
     */
    public char[] classify(int[] argb, int width, int height, BoardDetector.Board board) {
        char[] grid = new char[64];
        java.util.Arrays.fill(grid, '.');
        float shift = board.side / 8f * SHIFT_FRACTION;
        for (int vr = 0; vr < 8; vr++) {
            for (int vc = 0; vc < 8; vc++) {
                Sample s = sampleSquare(argb, width, height, board, vr, vc, 0f, 0f);
                if (s.variance < varianceThreshold) continue;
                Match best = match(s);
                if (best.dot < CONFIDENT_DOT) {
                    search:
                    for (int r = 1; r <= SHIFT_STEPS; r++) {
                        for (int sy = -r; sy <= r; sy++) {
                            for (int sx = -r; sx <= r; sx++) {
                                if (Math.max(Math.abs(sx), Math.abs(sy)) != r) continue;
                                Sample t = sampleSquare(argb, width, height, board, vr, vc,
                                        sx * shift, sy * shift);
                                if (t.variance < varianceThreshold * 0.5f) continue;
                                Match m = match(t);
                                if (m.dot > best.dot) best = m;
                                if (best.dot >= CONFIDENT_DOT) break search;
                            }
                        }
                    }
                }
                grid[toCanonical(vr, vc, whiteAtBottom)] = best.label;
            }
        }
        return grid;
    }

    private static final class Match {
        float dot;
        char label;
    }

    private Match match(Sample s) {
        float[] unit = unitVector(s.lum);
        Match m = new Match();
        m.dot = -2f;
        m.label = '.';
        for (int p = 0; p < prototypes.length; p++) {
            float d = dot(unit, prototypeVectors[p]);
            if (d > m.dot) {
                m.dot = d;
                m.label = prototypes[p];
            }
        }
        return m;
    }

    private static Sample sampleSquare(int[] argb, int width, int height,
                                       BoardDetector.Board board, int row, int col,
                                       float dx, float dy) {
        Sample s = new Sample();
        float cell = board.side / 8f;
        float cx = board.left + (col + 0.5f) * cell + dx;
        float cy = board.top + (row + 0.5f) * cell + dy;
        float half = cell * SAMPLE_HALF;
        float sum = 0f;
        int k = 0;
        for (int j = 0; j < FEAT; j++) {
            float ny = -1f + (j + 0.5f) * (2f / FEAT);
            float sy = cy + ny * half;
            for (int i = 0; i < FEAT; i++) {
                float nx = -1f + (i + 0.5f) * (2f / FEAT);
                float sx = cx + nx * half;
                float lum = luminanceBilinear(argb, width, height, sx, sy);
                s.lum[k++] = lum;
                sum += lum;
            }
        }
        s.mean = sum / COUNT;
        float sq = 0f;
        for (int i = 0; i < COUNT; i++) {
            float d = s.lum[i] - s.mean;
            sq += d * d;
        }
        s.variance = sq / COUNT;
        return s;
    }

    private static float luminanceBilinear(int[] argb, int w, int h, float x, float y) {
        if (x < 0) x = 0;
        if (y < 0) y = 0;
        if (x > w - 1.001f) x = w - 1.001f;
        if (y > h - 1.001f) y = h - 1.001f;
        int x0 = (int) x;
        int y0 = (int) y;
        float fx = x - x0;
        float fy = y - y0;
        float l00 = lum(argb[y0 * w + x0]);
        float l10 = lum(argb[y0 * w + x0 + 1]);
        float l01 = lum(argb[(y0 + 1) * w + x0]);
        float l11 = lum(argb[(y0 + 1) * w + x0 + 1]);
        float top = l00 + (l10 - l00) * fx;
        float bottom = l01 + (l11 - l01) * fx;
        return top + (bottom - top) * fy;
    }

    private static float lum(int p) {
        return (((p >> 16) & 0xFF) * 0.299f
                + ((p >> 8) & 0xFF) * 0.587f
                + (p & 0xFF) * 0.114f) / 255f;
    }

    private static float[] unitVector(float[] lum) {
        double mean = 0;
        for (float v : lum) mean += v;
        mean /= lum.length;
        float[] out = new float[lum.length];
        double sq = 0;
        for (int i = 0; i < lum.length; i++) {
            float d = (float) (lum[i] - mean);
            out[i] = d;
            sq += d * d;
        }
        float norm = (float) Math.sqrt(sq);
        if (norm > 1e-6f) {
            for (int i = 0; i < out.length; i++) out[i] /= norm;
        }
        return out;
    }

    private static float[] normalize(float[] v) {
        double sq = 0;
        for (float x : v) sq += x * x;
        float norm = (float) Math.sqrt(sq);
        float[] out = new float[v.length];
        if (norm > 1e-6f) {
            for (int i = 0; i < v.length; i++) out[i] = v[i] / norm;
        }
        return out;
    }

    private static float dot(float[] a, float[] b) {
        float s = 0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }
}
