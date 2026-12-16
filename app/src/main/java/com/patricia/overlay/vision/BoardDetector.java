package com.patricia.overlay.vision;

/**
 * Finds the chess board on screen.
 *
 * It searches for the largest 8x8 grid with a consistent two-colour checker
 * pattern. Corner patches are sampled because pieces sit in the square centre.
 * All methods are pure Java and run on a worker thread.
 */
public final class BoardDetector {

    public static final class Board {
        public final float left;
        public final float top;
        public final float side;
        public final double confidence;

        public Board(float left, float top, float side, double confidence) {
            this.left = left;
            this.top = top;
            this.side = side;
            this.confidence = confidence;
        }

        public float squareSize() {
            return side / 8f;
        }
    }

    private static final int WORK_MAX_EDGE = 480;
    // Final check uses median colours, so a few odd squares (last-move
    // highlight, arrows, coordinates, the overlay panel) do not break it.
    private static final double ACCEPT_THRESHOLD = 18.0;
    // The inner grid lines of a real board show a clear colour step.
    private static final double EDGE_THRESHOLD = 9.0;
    private static final double NOISE_FLOOR = 16.0;
    // The quick search expects the board to be at least 46% of the screen
    // width; the slower fallback search goes down to about a third.
    private static final double FAST_BOARD_FRACTION = 0.46;
    private static final double MIN_BOARD_FRACTION = 0.36;
    // Coarse search score needed to try the quick path.
    private static final double FAST_THRESHOLD = 7.5;

    private static final class Candidate {
        final int x;
        final int y;
        final int cell;
        final double score;

        Candidate(int x, int y, int cell, double score) {
            this.x = x;
            this.y = y;
            this.cell = cell;
            this.score = score;
        }

        int side() {
            return cell * 8;
        }
    }

    private static final class Integrals {
        final int w;
        final int h;
        final int wp;
        final int[] r;
        final int[] g;
        final int[] b;

        Integrals(int w, int h) {
            this.w = w;
            this.h = h;
            this.wp = w + 1;
            int size = (w + 1) * (h + 1);
            this.r = new int[size];
            this.g = new int[size];
            this.b = new int[size];
        }
    }

    private BoardDetector() {
    }

    public static Board locate(int[] argb, int width, int height) {
        if (argb == null || width < 96 || height < 96 || argb.length < width * height) {
            return null;
        }
        Board board = locateFast(argb, width, height);
        if (board != null) return board;
        return locateRobust(argb, width, height);
    }

    /**
     * Quick search used on every frame. It takes the single best coarse
     * candidate and aligns it on the full frame.
     */
    private static Board locateFast(int[] argb, int width, int height) {
        float scale = Math.min(1f, WORK_MAX_EDGE / (float) Math.max(width, height));
        int ww = Math.max(32, Math.round(width * scale));
        int wh = Math.max(32, Math.round(height * scale));
        int[] workPixels = (scale < 0.999f) ? downscale(argb, width, height, ww, wh) : argb;
        Integrals work = buildIntegrals(workPixels, ww, wh);

        int minDim = Math.min(ww, wh);
        int minCell = Math.max(7, (int) Math.floor(minDim * FAST_BOARD_FRACTION / 8.0));
        int maxCell = minDim / 8;
        if (maxCell < minCell) return null;

        Candidate best = null;
        for (int cell = minCell; cell <= maxCell; cell++) {
            int side = cell * 8;
            int posStep = Math.max(2, cell / 3);
            for (int y = 0; y + side <= wh; y += posStep) {
                for (int x = 0; x + side <= ww; x += posStep) {
                    double score = checkerScore(work, x, y, cell, false);
                    if (best == null || score > best.score) {
                        best = new Candidate(x, y, cell, score);
                    }
                }
            }
        }
        if (best == null) return null;
        // The coarse grid is sparse, so refine first and check the score after.
        best = refine(work, best, Math.max(3, best.cell / 2), 1);
        if (best == null || best.score < FAST_THRESHOLD) return null;

        Integrals full = (scale < 0.999f) ? buildIntegrals(argb, width, height) : work;
        int fCell = Math.max(7, Math.round(best.cell / scale));
        int cellRange = (scale < 0.999f) ? 2 : 1;
        int baseX = Math.round(best.x / scale);
        int baseY = Math.round(best.y / scale);
        Candidate fullBest = null;
        for (int dc = -cellRange; dc <= cellRange; dc++) {
            int cell = fCell + dc;
            int candSide = cell * 8;
            if (candSide > width || candSide > height) continue;
            int fx = clamp(baseX, 0, width - candSide);
            int fy = clamp(baseY, 0, height - candSide);
            Candidate start = refine(full, new Candidate(fx, fy, cell, 0), 6, 0);
            Candidate aligned = refineEdge(argb, width, height, start, 2);
            if (aligned == null || aligned.score < EDGE_THRESHOLD) continue;
            double robust = checkerScoreRobust(full, aligned.x, aligned.y, aligned.cell, true);
            if (robust < ACCEPT_THRESHOLD) continue;
            double rank = aligned.score * Math.min(robust, 1000.0);
            if (fullBest == null || rank > fullBest.score) {
                fullBest = new Candidate(aligned.x, aligned.y, aligned.cell, rank);
            }
        }
        if (fullBest == null) return null;
        double confidence = checkerScoreRobust(full, fullBest.x, fullBest.y, fullBest.cell, true);
        return new Board(fullBest.x, fullBest.y, fullBest.side(), confidence);
    }

    /**
     * Slower fallback search. It keeps the best position for every cell size
     * and checks each one, so it still finds the board when a highlight
     * lowers the contrast or the overlay panel covers part of the board.
     */
    private static Board locateRobust(int[] argb, int width, int height) {
        // Coarse search on a smaller copy. Keep the best position for every
        // cell size: the largest score can sit on a wrong size when part of
        // the board is covered or a square is highlighted.
        float scale = Math.min(1f, WORK_MAX_EDGE / (float) Math.max(width, height));
        int ww = Math.max(32, Math.round(width * scale));
        int wh = Math.max(32, Math.round(height * scale));
        int[] workPixels = (scale < 0.999f) ? downscale(argb, width, height, ww, wh) : argb;
        Integrals work = buildIntegrals(workPixels, ww, wh);

        int minDim = Math.min(ww, wh);
        int minCell = Math.max(7, (int) Math.floor(minDim * MIN_BOARD_FRACTION / 8.0));
        int maxCell = minDim / 8;
        if (maxCell < minCell) return null;

        Candidate[] perCell = new Candidate[maxCell - minCell + 1];
        for (int cell = minCell; cell <= maxCell; cell++) {
            int side = cell * 8;
            int posStep = Math.max(2, cell / 3);
            Candidate bestForCell = null;
            for (int y = 0; y + side <= wh; y += posStep) {
                for (int x = 0; x + side <= ww; x += posStep) {
                    double score = checkerScore(work, x, y, cell, false);
                    if (bestForCell == null || score > bestForCell.score) {
                        bestForCell = new Candidate(x, y, cell, score);
                    }
                }
            }
            perCell[cell - minCell] = bestForCell;
        }

        // Fine alignment on the full-resolution frame. The colour checker
        // score is flat for offsets up to a few pixels, so it only gives a
        // start position. The edge score looks at colour steps on the inner
        // square lines and has a sharp peak. Every coarse candidate is tried
        // and the final choice uses robust median colours plus the edges.
        Integrals full = (scale < 0.999f) ? buildIntegrals(argb, width, height) : work;
        Candidate best = null;
        double bestRank = -1;
        for (Candidate coarse : perCell) {
            if (coarse == null) continue;
            int fCell = Math.max(7, Math.round(coarse.cell / scale));
            float centerX = (coarse.x + coarse.cell * 4f) / scale;
            float centerY = (coarse.y + coarse.cell * 4f) / scale;
            for (int dc = -2; dc <= 2; dc++) {
                int cell = fCell + dc;
                int candSide = cell * 8;
                if (candSide > width || candSide > height) continue;
                int fx = clamp(Math.round(centerX - candSide / 2f), 0, width - candSide);
                int fy = clamp(Math.round(centerY - candSide / 2f), 0, height - candSide);
                Candidate start = refine(full, new Candidate(fx, fy, cell, 0), 6, 0);
                Candidate aligned = refineEdge(argb, width, height, start, 2);
                if (aligned == null || aligned.score < EDGE_THRESHOLD) continue;
                double robust = checkerScoreRobust(full, aligned.x, aligned.y, aligned.cell, true);
                if (robust < ACCEPT_THRESHOLD) continue;
                double rank = aligned.score * Math.min(robust, 1000.0);
                if (best == null || rank > bestRank) {
                    best = aligned;
                    bestRank = rank;
                }
            }
        }
        if (best == null) return null;

        double confidence = checkerScoreRobust(full, best.x, best.y, best.cell, true);
        return new Board(best.x, best.y, best.side(), confidence);
    }

    /**
     * Moves the candidate by a few pixels to put the inner square lines on the
     * colour steps of the board. Samples near the cell corners avoid pieces.
     */
    private static Candidate refineEdge(int[] argb, int w, int h,
                                       Candidate start, int radius) {
        int cell = start.cell;
        int side = cell * 8;
        int bestX = clamp(start.x, 0, Math.max(0, w - side));
        int bestY = clamp(start.y, 0, Math.max(0, h - side));
        Candidate best = new Candidate(bestX, bestY, cell,
                edgeScore(argb, w, h, bestX, bestY, cell));
        for (int dy = -radius; dy <= radius; dy++) {
            int y = start.y + dy;
            if (y < 0 || y + side > h) continue;
            for (int dx = -radius; dx <= radius; dx++) {
                int x = start.x + dx;
                if (x < 0 || x + side > w) continue;
                double sc = edgeScore(argb, w, h, x, y, cell);
                if (sc > best.score) best = new Candidate(x, y, cell, sc);
            }
        }
        return best;
    }

    private static double edgeScore(int[] argb, int w, int h, int x0, int y0, int cell) {
        double sum = 0;
        int n = 0;
        double[] fracs = {0.10, 0.18, 0.82, 0.90};
        for (int k = 1; k <= 7; k++) {
            int xb = x0 + k * cell;
            for (int r = 0; r < 8; r++) {
                int cy = y0 + r * cell;
                for (double f : fracs) {
                    int t = clamp((int) Math.round(f * cell), 0, cell - 1);
                    sum += Math.abs(lumAt(argb, w, h, xb + 1, cy + t)
                            - lumAt(argb, w, h, xb - 1, cy + t));
                    n++;
                }
            }
            int yb = y0 + k * cell;
            for (int c = 0; c < 8; c++) {
                int cx = x0 + c * cell;
                for (double f : fracs) {
                    int t = clamp((int) Math.round(f * cell), 0, cell - 1);
                    sum += Math.abs(lumAt(argb, w, h, cx + t, yb + 1)
                            - lumAt(argb, w, h, cx + t, yb - 1));
                    n++;
                }
            }
        }
        return n == 0 ? 0 : sum / n;
    }

    private static double lumAt(int[] argb, int w, int h, int x, int y) {
        if (x < 0) x = 0;
        if (y < 0) y = 0;
        if (x >= w) x = w - 1;
        if (y >= h) y = h - 1;
        int p = argb[y * w + x];
        return (((p >> 16) & 0xFF) * 299 + ((p >> 8) & 0xFF) * 587 + (p & 0xFF) * 114) / 1000.0;
    }

    private static int clamp(int v, int lo, int hi) {
        if (hi < lo) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    private static Candidate refine(Integrals in, Candidate start, int radius, int cellDelta) {
        Candidate best = null;
        for (int dc = -cellDelta; dc <= cellDelta; dc++) {
            int cell = start.cell + dc;
            if (cell < 7) continue;
            int side = cell * 8;
            int minX = Math.max(0, start.x - radius);
            int maxX = Math.min(in.w - side, start.x + radius);
            int minY = Math.max(0, start.y - radius);
            int maxY = Math.min(in.h - side, start.y + radius);
            if (maxX < minX || maxY < minY) continue;
            for (int y = minY; y <= maxY; y++) {
                for (int x = minX; x <= maxX; x++) {
                    double sc = checkerScore(in, x, y, cell, true);
                    if (best == null || sc > best.score) {
                        best = new Candidate(x, y, cell, sc);
                    }
                }
            }
        }
        return best == null ? start : best;
    }

    private static double checkerScore(Integrals in, int x0, int y0, int cell, boolean tight) {
        // Wide corners give a smooth peak for the coarse scan. Tight corners
        // sit in the outer board colour and give precise alignment.
        int patch = tight ? Math.max(2, cell / 12) : Math.max(2, cell / 6);
        int inset = tight ? Math.max(1, cell / 16) : Math.max(2, cell / 7);
        int patchArea = patch * patch;

        double[] aR = new double[32], aG = new double[32], aB = new double[32];
        double[] bR = new double[32], bG = new double[32], bB = new double[32];
        int ai = 0, bi = 0;
        double[] cR = new double[4], cG = new double[4], cB = new double[4];

        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                int cx = x0 + f * cell;
                int cy = y0 + r * cell;
                int fx = cx + cell - inset - patch;
                int fy = cy + cell - inset - patch;

                cR[0] = boxMean(in.r, in.wp, cx + inset, cy + inset, patch, patch, patchArea);
                cG[0] = boxMean(in.g, in.wp, cx + inset, cy + inset, patch, patch, patchArea);
                cB[0] = boxMean(in.b, in.wp, cx + inset, cy + inset, patch, patch, patchArea);

                cR[1] = boxMean(in.r, in.wp, fx, cy + inset, patch, patch, patchArea);
                cG[1] = boxMean(in.g, in.wp, fx, cy + inset, patch, patch, patchArea);
                cB[1] = boxMean(in.b, in.wp, fx, cy + inset, patch, patch, patchArea);

                cR[2] = boxMean(in.r, in.wp, cx + inset, fy, patch, patch, patchArea);
                cG[2] = boxMean(in.g, in.wp, cx + inset, fy, patch, patch, patchArea);
                cB[2] = boxMean(in.b, in.wp, cx + inset, fy, patch, patch, patchArea);

                cR[3] = boxMean(in.r, in.wp, fx, fy, patch, patch, patchArea);
                cG[3] = boxMean(in.g, in.wp, fx, fy, patch, patch, patchArea);
                cB[3] = boxMean(in.b, in.wp, fx, fy, patch, patch, patchArea);

                double mr = median4(cR);
                double mg = median4(cG);
                double mb = median4(cB);
                if (((r + f) & 1) == 0) {
                    aR[ai] = mr; aG[ai] = mg; aB[ai] = mb; ai++;
                } else {
                    bR[bi] = mr; bG[bi] = mg; bB[bi] = mb; bi++;
                }
            }
        }

        double amR = mean(aR), amG = mean(aG), amB = mean(aB);
        double bmR = mean(bR), bmG = mean(bG), bmB = mean(bB);
        double sep2 = sq(amR - bmR) + sq(amG - bmG) + sq(amB - bmB);
        double varA = variance(aR, amR) + variance(aG, amG) + variance(aB, amB);
        double varB = variance(bR, bmR) + variance(bG, bmG) + variance(bB, bmB);
        return sep2 / (NOISE_FLOOR + varA + varB);
    }

    /**
     * Like checkerScore, but uses median colours and median absolute
     * deviation. A couple of highlighted or covered squares do not lower the
     * score. It is only used on a few refined candidates, not on every coarse
     * scan position, so the cost stays low.
     */
    private static double checkerScoreRobust(Integrals in, int x0, int y0, int cell, boolean tight) {
        int patch = tight ? Math.max(2, cell / 12) : Math.max(2, cell / 6);
        int inset = tight ? Math.max(1, cell / 16) : Math.max(2, cell / 7);
        int patchArea = patch * patch;

        double[] aR = new double[32], aG = new double[32], aB = new double[32];
        double[] bR = new double[32], bG = new double[32], bB = new double[32];
        int ai = 0, bi = 0;
        double[] cR = new double[4], cG = new double[4], cB = new double[4];
        for (int r = 0; r < 8; r++) {
            for (int f = 0; f < 8; f++) {
                int cx = x0 + f * cell;
                int cy = y0 + r * cell;
                int fx = cx + cell - inset - patch;
                int fy = cy + cell - inset - patch;
                cR[0] = boxMean(in.r, in.wp, cx + inset, cy + inset, patch, patch, patchArea);
                cG[0] = boxMean(in.g, in.wp, cx + inset, cy + inset, patch, patch, patchArea);
                cB[0] = boxMean(in.b, in.wp, cx + inset, cy + inset, patch, patch, patchArea);
                cR[1] = boxMean(in.r, in.wp, fx, cy + inset, patch, patch, patchArea);
                cG[1] = boxMean(in.g, in.wp, fx, cy + inset, patch, patch, patchArea);
                cB[1] = boxMean(in.b, in.wp, fx, cy + inset, patch, patch, patchArea);
                cR[2] = boxMean(in.r, in.wp, cx + inset, fy, patch, patch, patchArea);
                cG[2] = boxMean(in.g, in.wp, cx + inset, fy, patch, patch, patchArea);
                cB[2] = boxMean(in.b, in.wp, cx + inset, fy, patch, patch, patchArea);
                cR[3] = boxMean(in.r, in.wp, fx, fy, patch, patch, patchArea);
                cG[3] = boxMean(in.g, in.wp, fx, fy, patch, patch, patchArea);
                cB[3] = boxMean(in.b, in.wp, fx, fy, patch, patch, patchArea);
                double mr = median4(cR), mg = median4(cG), mb = median4(cB);
                if (((r + f) & 1) == 0) {
                    aR[ai] = mr; aG[ai] = mg; aB[ai] = mb; ai++;
                } else {
                    bR[bi] = mr; bG[bi] = mg; bB[bi] = mb; bi++;
                }
            }
        }
        double amR = median(aR), amG = median(aG), amB = median(aB);
        double bmR = median(bR), bmG = median(bG), bmB = median(bB);
        double sep2 = sq(amR - bmR) + sq(amG - bmG) + sq(amB - bmB);
        double dispA = sq(mad(aR, amR)) + sq(mad(aG, amG)) + sq(mad(aB, amB));
        double dispB = sq(mad(bR, bmR)) + sq(mad(bG, bmG)) + sq(mad(bB, bmB));
        return sep2 / (NOISE_FLOOR + dispA + dispB);
    }

    private static double median(double[] v) {
        double[] c = v.clone();
        java.util.Arrays.sort(c);
        int n = c.length;
        return (n & 1) == 1 ? c[n / 2] : (c[n / 2 - 1] + c[n / 2]) * 0.5;
    }

    private static double mad(double[] v, double med) {
        double[] d = new double[v.length];
        for (int i = 0; i < v.length; i++) d[i] = Math.abs(v[i] - med);
        java.util.Arrays.sort(d);
        return d[d.length / 2];
    }

    private static double boxMean(int[] ii, int wp, int x, int y, int w, int h, int area) {
        int a = y * wp + x;
        int b = y * wp + (x + w);
        int c = (y + h) * wp + x;
        int d = (y + h) * wp + (x + w);
        return (ii[d] - ii[b] - ii[c] + ii[a]) / (double) area;
    }

    private static double median4(double[] a) {
        double t;
        if (a[0] > a[1]) { t = a[0]; a[0] = a[1]; a[1] = t; }
        if (a[2] > a[3]) { t = a[2]; a[2] = a[3]; a[3] = t; }
        if (a[0] > a[2]) { t = a[0]; a[0] = a[2]; a[2] = t; }
        if (a[1] > a[3]) { t = a[1]; a[1] = a[3]; a[3] = t; }
        if (a[1] > a[2]) { t = a[1]; a[1] = a[2]; a[2] = t; }
        return (a[1] + a[2]) * 0.5;
    }

    private static double mean(double[] v) {
        double s = 0;
        for (double x : v) s += x;
        return s / v.length;
    }

    private static double variance(double[] v, double m) {
        double s = 0;
        for (double x : v) s += (x - m) * (x - m);
        return s / v.length;
    }

    private static double sq(double x) {
        return x * x;
    }

    private static int[] downscale(int[] src, int sw, int sh, int dw, int dh) {
        int[] dst = new int[dw * dh];
        for (int y = 0; y < dh; y++) {
            int sy = (int) ((y + 0.5f) * sh / dh);
            if (sy >= sh) sy = sh - 1;
            int srcRow = sy * sw;
            int dstRow = y * dw;
            for (int x = 0; x < dw; x++) {
                int sx = (int) ((x + 0.5f) * sw / dw);
                if (sx >= sw) sx = sw - 1;
                dst[dstRow + x] = src[srcRow + sx];
            }
        }
        return dst;
    }

    private static Integrals buildIntegrals(int[] argb, int w, int h) {
        Integrals in = new Integrals(w, h);
        int wp = in.wp;
        for (int y = 0; y < h; y++) {
            int rowSumR = 0, rowSumG = 0, rowSumB = 0;
            int srcBase = y * w;
            int dstBase = (y + 1) * wp;
            int prevBase = y * wp;
            for (int x = 0; x < w; x++) {
                int p = argb[srcBase + x];
                rowSumR += (p >> 16) & 0xFF;
                rowSumG += (p >> 8) & 0xFF;
                rowSumB += p & 0xFF;
                int idx = dstBase + x + 1;
                in.r[idx] = in.r[prevBase + x + 1] + rowSumR;
                in.g[idx] = in.g[prevBase + x + 1] + rowSumG;
                in.b[idx] = in.b[prevBase + x + 1] + rowSumB;
            }
        }
        return in;
    }
}
