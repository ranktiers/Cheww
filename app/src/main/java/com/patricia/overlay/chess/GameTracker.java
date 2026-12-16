package com.patricia.overlay.chess;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Tracks the game from screen observations.
 *
 * A new board only gets accepted if it matches the result of a legal move.
 * Small reading errors (one or two wrong squares) are repaired by choosing the
 * closest legal successor and waiting for a second identical frame.
 */
public final class GameTracker {

    public enum Kind {SAME, RESTORED, ADVANCED, PENDING, REJECTED}

    public static final class Outcome {
        public final Kind kind;
        public final ChessPosition position;
        public final Move move;
        public final String san;
        public final int distance;
        public final int historyIndex;

        Outcome(Kind kind, ChessPosition position, Move move, String san,
                int distance, int historyIndex) {
            this.kind = kind;
            this.position = position;
            this.move = move;
            this.san = san;
            this.distance = distance;
            this.historyIndex = historyIndex;
        }
    }

    private static final int MAX_REPAIR_DISTANCE = 2;

    private final List<ChessPosition> timeline = new ArrayList<>();
    private int cursor = 0;

    private String pendingParentFen;
    private Move pendingMove;
    private ChessPosition pendingNext;
    private String pendingSan;
    private char[] pendingObserved;
    private int pendingCount;

    public GameTracker(ChessPosition start) {
        timeline.add(start);
    }

    public synchronized ChessPosition current() {
        return timeline.get(cursor);
    }

    public synchronized void reset(ChessPosition position) {
        timeline.clear();
        timeline.add(position);
        cursor = 0;
        clearPending();
    }

    public synchronized Outcome observe(char[] observed) {
        ChessPosition current = timeline.get(cursor);
        char[] currentGrid = current.grid();
        if (Arrays.equals(observed, currentGrid)) {
            clearPending();
            return new Outcome(Kind.SAME, current, null, null, 0, cursor);
        }

        // Takeback, redo, or a repeated position already in this game.
        int bestHistory = -1;
        int bestHistoryDistance = 99;
        for (int dist = 1; dist < timeline.size(); dist++) {
            int[] candidates = {cursor - dist, cursor + dist};
            for (int idx : candidates) {
                if (idx < 0 || idx >= timeline.size()) continue;
                int d = hamming(observed, timeline.get(idx).grid());
                if (d < bestHistoryDistance) {
                    bestHistoryDistance = d;
                    bestHistory = idx;
                }
            }
            if (bestHistoryDistance == 0) break;
        }
        if (bestHistory >= 0 && bestHistoryDistance == 0) {
            cursor = bestHistory;
            clearPending();
            ChessPosition restored = timeline.get(cursor);
            return new Outcome(Kind.RESTORED, restored, null, null, 0, cursor);
        }

        // Find legal successors and measure how close each one is.
        List<Move> moves = current.legalMoves();
        int bestDistance = 99;
        int secondDistance = 99;
        Move bestMove = null;
        ChessPosition bestNext = null;
        for (Move m : moves) {
            ChessPosition next = current.apply(m);
            int d = hamming(observed, next.grid());
            if (d < bestDistance) {
                secondDistance = bestDistance;
                bestDistance = d;
                bestMove = m;
                bestNext = next;
            } else if (d < secondDistance) {
                secondDistance = d;
            }
        }

        if (bestMove == null || bestDistance > MAX_REPAIR_DISTANCE) {
            clearPending();
            return new Outcome(Kind.REJECTED, current, null, null, bestDistance, cursor);
        }

        boolean unique = bestDistance < secondDistance;
        if (!unique) {
            // An earlier pending frame can resolve a tie between two legal moves.
            if (pendingMove != null && pendingParentFen != null
                    && pendingParentFen.equals(current.toFen())
                    && pendingObserved != null && Arrays.equals(pendingObserved, observed)) {
                Move matched = null;
                ChessPosition matchedNext = null;
                for (Move m : moves) {
                    if (!m.equals(pendingMove)) continue;
                    matched = m;
                    matchedNext = current.apply(m);
                    break;
                }
                if (matched != null && hamming(observed, matchedNext.grid()) == bestDistance) {
                    clearPending();
                    return new Outcome(Kind.REJECTED, current, null, null, bestDistance, cursor);
                }
            }
            clearPending();
            return new Outcome(Kind.REJECTED, current, null, null, bestDistance, cursor);
        }

        if (bestDistance == 0) {
            String san = current.toSan(bestMove);
            advance(bestMove, bestNext);
            return new Outcome(Kind.ADVANCED, bestNext, bestMove, san, 0, cursor);
        }

        String parentFen = current.toFen();
        if (pendingMove != null && pendingMove.equals(bestMove)
                && parentFen.equals(pendingParentFen)
                && pendingObserved != null && Arrays.equals(pendingObserved, observed)) {
            pendingCount++;
        } else {
            pendingCount = 1;
        }
        pendingParentFen = parentFen;
        pendingMove = bestMove;
        pendingNext = bestNext;
        pendingObserved = observed.clone();
        pendingSan = current.toSan(bestMove);

        if (pendingCount >= 2) {
            String san = pendingSan;
            ChessPosition next = pendingNext;
            Move move = pendingMove;
            clearPending();
            advance(move, next);
            return new Outcome(Kind.ADVANCED, next, move, san, bestDistance, cursor);
        }
        return new Outcome(Kind.PENDING, current, bestMove, pendingSan,
                bestDistance, cursor);
    }

    private void advance(Move move, ChessPosition next) {
        while (timeline.size() > cursor + 1) {
            timeline.remove(timeline.size() - 1);
        }
        timeline.add(next);
        cursor = timeline.size() - 1;
    }

    private void clearPending() {
        pendingParentFen = null;
        pendingMove = null;
        pendingNext = null;
        pendingSan = null;
        pendingObserved = null;
        pendingCount = 0;
    }

    private static int hamming(char[] a, char[] b) {
        int d = 0;
        for (int i = 0; i < 64; i++) {
            if (a[i] != b[i]) d++;
        }
        return d;
    }
}
