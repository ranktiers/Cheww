package com.patricia.overlay.chess;

import java.util.Objects;

/** A chess move from one square to another, with optional promotion. */
public final class Move {
    public final int from;
    public final int to;
    /** 0, or one of q, r, b, n. */
    public final char promotion;

    public Move(int from, int to, char promotion) {
        this.from = from;
        this.to = to;
        this.promotion = promotion;
    }

    public String uci() {
        String s = ChessPosition.squareName(from) + ChessPosition.squareName(to);
        return promotion == 0 ? s : s + promotion;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Move)) return false;
        Move m = (Move) o;
        return from == m.from && to == m.to && promotion == m.promotion;
    }

    @Override
    public int hashCode() {
        return Objects.hash(from, to, promotion);
    }

    @Override
    public String toString() {
        return uci();
    }
}
