package com.patricia.overlay.chess;

/** The colour a player controls. */
public enum Side {
    WHITE,
    BLACK;

    public boolean isWhite() {
        return this == WHITE;
    }

    public boolean isBlack() {
        return this == BLACK;
    }

    public Side other() {
        return this == WHITE ? BLACK : WHITE;
    }

    public String label() {
        return this == WHITE ? "White" : "Black";
    }

    public static Side fromPref(String value) {
        return "black".equals(value) ? BLACK : WHITE;
    }
}
