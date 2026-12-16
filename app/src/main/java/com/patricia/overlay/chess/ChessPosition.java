package com.patricia.overlay.chess;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Standard chess position with legal move generation.
 *
 * Board indices are in FEN orientation: 0 = a8, 7 = h8, 56 = a1, 63 = h1.
 * This is also the order used by the vision classifier.
 */
public final class ChessPosition {

    public static final String START_FEN =
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

    private static final int[][] KNIGHT_DELTAS = {
            {-2, -1}, {-2, 1}, {-1, -2}, {-1, 2},
            {1, -2}, {1, 2}, {2, -1}, {2, 1}
    };
    private static final int[][] KING_DELTAS = {
            {-1, -1}, {-1, 0}, {-1, 1}, {0, -1},
            {0, 1}, {1, -1}, {1, 0}, {1, 1}
    };
    private static final int[][] ROOK_DIRS = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
    private static final int[][] BISHOP_DIRS = {{-1, -1}, {-1, 1}, {1, -1}, {1, 1}};

    private final char[] board;
    private final boolean whiteToMove;
    private final boolean whiteKingSide;
    private final boolean whiteQueenSide;
    private final boolean blackKingSide;
    private final boolean blackQueenSide;
    private final int epSquare;
    private final int halfmoveClock;
    private final int fullmoveNumber;

    public ChessPosition(char[] board, boolean whiteToMove,
                         boolean whiteKingSide, boolean whiteQueenSide,
                         boolean blackKingSide, boolean blackQueenSide,
                         int epSquare, int halfmoveClock, int fullmoveNumber) {
        this.board = board.clone();
        this.whiteToMove = whiteToMove;
        this.whiteKingSide = whiteKingSide;
        this.whiteQueenSide = whiteQueenSide;
        this.blackKingSide = blackKingSide;
        this.blackQueenSide = blackQueenSide;
        this.epSquare = epSquare;
        this.halfmoveClock = halfmoveClock;
        this.fullmoveNumber = fullmoveNumber;
    }

    private ChessPosition(ChessPosition other) {
        this.board = other.board.clone();
        this.whiteToMove = other.whiteToMove;
        this.whiteKingSide = other.whiteKingSide;
        this.whiteQueenSide = other.whiteQueenSide;
        this.blackKingSide = other.blackKingSide;
        this.blackQueenSide = other.blackQueenSide;
        this.epSquare = other.epSquare;
        this.halfmoveClock = other.halfmoveClock;
        this.fullmoveNumber = other.fullmoveNumber;
    }

    public static ChessPosition start() {
        return fromFen(START_FEN);
    }

    public static ChessPosition fromFen(String fen) {
        String[] parts = fen.trim().split("\\s+");
        if (parts.length < 4) {
            throw new IllegalArgumentException("Bad FEN: " + fen);
        }
        char[] b = new char[64];
        java.util.Arrays.fill(b, '.');
        String[] ranks = parts[0].split("/");
        if (ranks.length != 8) {
            throw new IllegalArgumentException("Bad FEN ranks: " + fen);
        }
        for (int r = 0; r < 8; r++) {
            int file = 0;
            for (int i = 0; i < ranks[r].length(); i++) {
                char c = ranks[r].charAt(i);
                if (c >= '1' && c <= '8') {
                    file += c - '0';
                } else if (file < 8) {
                    b[r * 8 + file] = c;
                    file++;
                }
            }
            if (file != 8) {
                throw new IllegalArgumentException("Bad FEN rank: " + ranks[r]);
            }
        }
        boolean white = !"b".equals(parts[1]);
        boolean wk = false, wq = false, bk = false, bq = false;
        String castle = parts[2];
        if (!"-".equals(castle)) {
            wk = castle.indexOf('K') >= 0;
            wq = castle.indexOf('Q') >= 0;
            bk = castle.indexOf('k') >= 0;
            bq = castle.indexOf('q') >= 0;
        }
        int ep = -1;
        if (!"-".equals(parts[3]) && parts[3].length() == 2) {
            ep = squareIndex(parts[3]);
        }
        int half = 0, full = 1;
        try {
            if (parts.length > 4) half = Integer.parseInt(parts[4]);
            if (parts.length > 5) full = Integer.parseInt(parts[5]);
        } catch (NumberFormatException ignored) {
            // Keep defaults for malformed counters.
        }
        return new ChessPosition(b, white, wk, wq, bk, bq, ep, half, full);
    }

    public char[] grid() {
        return board.clone();
    }

    public char pieceAt(int index) {
        return board[index];
    }

    public boolean isWhiteToMove() {
        return whiteToMove;
    }

    public int halfmoveClock() {
        return halfmoveClock;
    }

    public int fullmoveNumber() {
        return fullmoveNumber;
    }

    public String toFen() {
        StringBuilder sb = new StringBuilder(80);
        for (int r = 0; r < 8; r++) {
            int empty = 0;
            for (int f = 0; f < 8; f++) {
                char c = board[r * 8 + f];
                if (c == '.') {
                    empty++;
                } else {
                    if (empty > 0) {
                        sb.append(empty);
                        empty = 0;
                    }
                    sb.append(c);
                }
            }
            if (empty > 0) sb.append(empty);
            if (r < 7) sb.append('/');
        }
        sb.append(whiteToMove ? " w " : " b ");
        String castle = "";
        if (whiteKingSide) castle += "K";
        if (whiteQueenSide) castle += "Q";
        if (blackKingSide) castle += "k";
        if (blackQueenSide) castle += "q";
        sb.append(castle.isEmpty() ? "-" : castle).append(' ');
        sb.append(epSquare < 0 ? "-" : squareName(epSquare)).append(' ');
        sb.append(halfmoveClock).append(' ').append(fullmoveNumber);
        return sb.toString();
    }

    public static int squareIndex(String name) {
        if (name == null || name.length() < 2) return -1;
        int file = Character.toLowerCase(name.charAt(0)) - 'a';
        int rank = name.charAt(1) - '0';
        if (file < 0 || file > 7 || rank < 1 || rank > 8) return -1;
        return (8 - rank) * 8 + file;
    }

    public static String squareName(int index) {
        int file = index & 7;
        int rank = 8 - (index >> 3);
        return "" + (char) ('a' + file) + rank;
    }

    private static boolean onBoard(int row, int col) {
        return row >= 0 && row < 8 && col >= 0 && col < 8;
    }

    private static boolean isWhite(char c) {
        return c >= 'A' && c <= 'Z';
    }

    private static boolean isBlack(char c) {
        return c >= 'a' && c <= 'z';
    }

    private static char lower(char c) {
        return Character.toLowerCase(c);
    }

    public int findKing(boolean white) {
        char king = white ? 'K' : 'k';
        for (int i = 0; i < 64; i++) {
            if (board[i] == king) return i;
        }
        return -1;
    }

    public boolean inCheck(boolean white) {
        int king = findKing(white);
        return king >= 0 && isAttacked(king, !white);
    }

    /** Tests if a square is attacked by the given colour. */
    public boolean isAttacked(int square, boolean byWhite) {
        int row = square >> 3;
        int col = square & 7;

        // Pawns.
        int pawnRow = byWhite ? row + 1 : row - 1;
        char pawn = byWhite ? 'P' : 'p';
        if (onBoard(pawnRow, col - 1) && board[pawnRow * 8 + col - 1] == pawn) return true;
        if (onBoard(pawnRow, col + 1) && board[pawnRow * 8 + col + 1] == pawn) return true;

        // Knights.
        char knight = byWhite ? 'N' : 'n';
        for (int[] d : KNIGHT_DELTAS) {
            int r = row + d[0], c = col + d[1];
            if (onBoard(r, c) && board[r * 8 + c] == knight) return true;
        }

        // King.
        char king = byWhite ? 'K' : 'k';
        for (int[] d : KING_DELTAS) {
            int r = row + d[0], c = col + d[1];
            if (onBoard(r, c) && board[r * 8 + c] == king) return true;
        }

        // Rook and queen rays.
        char rook = byWhite ? 'R' : 'r';
        char queen = byWhite ? 'Q' : 'q';
        for (int[] d : ROOK_DIRS) {
            int r = row + d[0], c = col + d[1];
            while (onBoard(r, c)) {
                char p = board[r * 8 + c];
                if (p != '.') {
                    if (p == rook || p == queen) return true;
                    break;
                }
                r += d[0];
                c += d[1];
            }
        }

        // Bishop and queen rays.
        char bishop = byWhite ? 'B' : 'b';
        for (int[] d : BISHOP_DIRS) {
            int r = row + d[0], c = col + d[1];
            while (onBoard(r, c)) {
                char p = board[r * 8 + c];
                if (p != '.') {
                    if (p == bishop || p == queen) return true;
                    break;
                }
                r += d[0];
                c += d[1];
            }
        }
        return false;
    }

    public List<Move> legalMoves() {
        List<Move> pseudo = new ArrayList<>(48);
        boolean white = whiteToMove;
        for (int idx = 0; idx < 64; idx++) {
            char p = board[idx];
            if (p == '.') continue;
            if (white != isWhite(p)) continue;
            int row = idx >> 3;
            int col = idx & 7;
            char type = lower(p);
            switch (type) {
                case 'p':
                    addPawnMoves(pseudo, idx, row, col, white);
                    break;
                case 'n':
                    for (int[] d : KNIGHT_DELTAS) {
                        int r = row + d[0], c = col + d[1];
                        if (!onBoard(r, c)) continue;
                        int to = r * 8 + c;
                        if (canLandOn(to, white)) pseudo.add(new Move(idx, to, (char) 0));
                    }
                    break;
                case 'k':
                    for (int[] d : KING_DELTAS) {
                        int r = row + d[0], c = col + d[1];
                        if (!onBoard(r, c)) continue;
                        int to = r * 8 + c;
                        if (canLandOn(to, white)) pseudo.add(new Move(idx, to, (char) 0));
                    }
                    break;
                case 'b':
                    addSliding(pseudo, idx, row, col, white, BISHOP_DIRS);
                    break;
                case 'r':
                    addSliding(pseudo, idx, row, col, white, ROOK_DIRS);
                    break;
                case 'q':
                    addSliding(pseudo, idx, row, col, white, ROOK_DIRS);
                    addSliding(pseudo, idx, row, col, white, BISHOP_DIRS);
                    break;
                default:
                    break;
            }
        }
        if (white) {
            addCastles(pseudo, true);
        } else {
            addCastles(pseudo, false);
        }

        List<Move> legal = new ArrayList<>(pseudo.size());
        for (Move m : pseudo) {
            ChessPosition next = applyUnchecked(m);
            int king = next.findKing(white);
            if (king >= 0 && !next.isAttacked(king, !white)) {
                legal.add(m);
            }
        }
        return legal;
    }

    private boolean canLandOn(int to, boolean white) {
        char target = board[to];
        return target == '.' || (white ? isBlack(target) : isWhite(target));
    }

    private void addSliding(List<Move> out, int from, int row, int col,
                            boolean white, int[][] dirs) {
        for (int[] d : dirs) {
            int r = row + d[0], c = col + d[1];
            while (onBoard(r, c)) {
                int to = r * 8 + c;
                char target = board[to];
                if (target == '.') {
                    out.add(new Move(from, to, (char) 0));
                } else {
                    if (white ? isBlack(target) : isWhite(target)) {
                        out.add(new Move(from, to, (char) 0));
                    }
                    break;
                }
                r += d[0];
                c += d[1];
            }
        }
    }

    private void addPawnMoves(List<Move> out, int from, int row, int col, boolean white) {
        int dir = white ? -1 : 1;
        int startRow = white ? 6 : 1;
        int promoRow = white ? 0 : 7;
        int oneRow = row + dir;
        if (!onBoard(oneRow, col)) return;
        int one = oneRow * 8 + col;
        if (board[one] == '.') {
            addPawnMove(out, from, one, oneRow == promoRow);
            if (row == startRow) {
                int twoRow = row + 2 * dir;
                int two = twoRow * 8 + col;
                if (onBoard(twoRow, col) && board[two] == '.') {
                    out.add(new Move(from, two, (char) 0));
                }
            }
        }
        for (int dc : new int[]{-1, 1}) {
            int c = col + dc;
            if (!onBoard(oneRow, c)) continue;
            int to = oneRow * 8 + c;
            char target = board[to];
            boolean normalCapture = white ? isBlack(target) : isWhite(target);
            boolean enPassant = to == epSquare && target == '.';
            if (enPassant) {
                int captured = to + (white ? 8 : -8);
                char expected = white ? 'p' : 'P';
                if (captured < 0 || captured >= 64 || board[captured] != expected) {
                    enPassant = false;
                }
            }
            if (normalCapture || enPassant) {
                addPawnMove(out, from, to, oneRow == promoRow);
            }
        }
    }

    private void addPawnMove(List<Move> out, int from, int to, boolean promotion) {
        if (promotion) {
            out.add(new Move(from, to, 'q'));
            out.add(new Move(from, to, 'r'));
            out.add(new Move(from, to, 'b'));
            out.add(new Move(from, to, 'n'));
        } else {
            out.add(new Move(from, to, (char) 0));
        }
    }

    private void addCastles(List<Move> out, boolean white) {
        if (white) {
            if (!whiteKingSide && !whiteQueenSide) return;
            if (board[60] != 'K') return;
            if (isAttacked(60, false)) return;
            if (whiteKingSide && board[63] == 'R' && board[61] == '.' && board[62] == '.'
                    && !isAttacked(61, false) && !isAttacked(62, false)) {
                out.add(new Move(60, 62, (char) 0));
            }
            if (whiteQueenSide && board[56] == 'R' && board[57] == '.' && board[58] == '.'
                    && board[59] == '.' && !isAttacked(59, false) && !isAttacked(58, false)) {
                out.add(new Move(60, 58, (char) 0));
            }
        } else {
            if (!blackKingSide && !blackQueenSide) return;
            if (board[4] != 'k') return;
            if (isAttacked(4, true)) return;
            if (blackKingSide && board[7] == 'r' && board[5] == '.' && board[6] == '.'
                    && !isAttacked(5, true) && !isAttacked(6, true)) {
                out.add(new Move(4, 6, (char) 0));
            }
            if (blackQueenSide && board[0] == 'r' && board[1] == '.' && board[2] == '.'
                    && board[3] == '.' && !isAttacked(3, true) && !isAttacked(2, true)) {
                out.add(new Move(4, 2, (char) 0));
            }
        }
    }

    /** Applies a legal move and returns the new position. */
    public ChessPosition apply(Move move) {
        return applyUnchecked(move);
    }

    private ChessPosition applyUnchecked(Move m) {
        ChessPosition n = new ChessPosition(this);
        boolean white = n.whiteToMove;
        char piece = n.board[m.from];
        char type = lower(piece);
        char target = n.board[m.to];
        boolean diagonal = ((m.from & 7) != (m.to & 7));
        boolean epCapture = type == 'p' && diagonal && target == '.';
        boolean capture = target != '.' || epCapture;

        n.board[m.from] = '.';
        if (m.promotion != 0) {
            n.board[m.to] = white ? Character.toUpperCase(m.promotion) : lower(m.promotion);
        } else {
            n.board[m.to] = piece;
        }
        if (epCapture) {
            int captured = m.to + (white ? 8 : -8);
            if (captured >= 0 && captured < 64) n.board[captured] = '.';
        }

        boolean wk = n.whiteKingSide, wq = n.whiteQueenSide;
        boolean bk = n.blackKingSide, bq = n.blackQueenSide;

        // Castling rook movement.
        if (type == 'k' && Math.abs((m.to & 7) - (m.from & 7)) == 2) {
            int row = m.from >> 3;
            if ((m.to & 7) == 6) {
                n.board[row * 8 + 5] = n.board[row * 8 + 7];
                n.board[row * 8 + 7] = '.';
            } else if ((m.to & 7) == 2) {
                n.board[row * 8 + 3] = n.board[row * 8 + 0];
                n.board[row * 8 + 0] = '.';
            }
        }

        if (piece == 'K') { wk = false; wq = false; }
        if (piece == 'k') { bk = false; bq = false; }
        if (m.from == 63 || m.to == 63) wk = false;
        if (m.from == 56 || m.to == 56) wq = false;
        if (m.from == 7 || m.to == 7) bk = false;
        if (m.from == 0 || m.to == 0) bq = false;

        int newEp = -1;
        if (type == 'p' && Math.abs(m.to - m.from) == 16) {
            newEp = (m.from + m.to) / 2;
        }

        int newHalf = (type == 'p' || capture) ? 0 : n.halfmoveClock + 1;
        int newFull = white ? n.fullmoveNumber : n.fullmoveNumber + 1;

        return new ChessPosition(n.board, !white, wk, wq, bk, bq,
                newEp, newHalf, newFull);
    }

    /** Returns the matching legal move for a UCI string, or null. */
    public Move parseUci(String uci) {
        if (uci == null || uci.length() < 4) return null;
        int from = squareIndex(uci.substring(0, 2));
        int to = squareIndex(uci.substring(2, 4));
        if (from < 0 || to < 0) return null;
        char promo = 0;
        if (uci.length() >= 5) {
            char p = Character.toLowerCase(uci.charAt(4));
            if (p == 'q' || p == 'r' || p == 'b' || p == 'n') promo = p;
        }
        for (Move m : legalMoves()) {
            if (m.from == from && m.to == to && m.promotion == promo) return m;
        }
        return null;
    }

    /** Converts a legal move to short algebraic notation. */
    public String toSan(Move move) {
        char piece = board[move.from];
        char type = lower(piece);
        boolean capture = board[move.to] != '.';
        boolean diagonal = ((move.from & 7) != (move.to & 7));
        if (type == 'p' && diagonal && board[move.to] == '.') capture = true;

        StringBuilder sb = new StringBuilder(8);
        if (type == 'k' && Math.abs((move.to & 7) - (move.from & 7)) == 2) {
            sb.append((move.to & 7) == 6 ? "O-O" : "O-O-O");
        } else {
            if (type != 'p') {
                sb.append(Character.toUpperCase(type));
                boolean need = false;
                boolean sameFile = false, sameRank = false;
                for (Move other : legalMoves()) {
                    if (other.from == move.from || other.to != move.to) continue;
                    char otherPiece = board[other.from];
                    if (lower(otherPiece) != type || isWhite(otherPiece) != isWhite(piece)) continue;
                    need = true;
                    if ((other.from & 7) == (move.from & 7)) sameFile = true;
                    if ((other.from >> 3) == (move.from >> 3)) sameRank = true;
                }
                if (need) {
                    if (!sameFile) {
                        sb.append((char) ('a' + (move.from & 7)));
                    } else if (!sameRank) {
                        sb.append((char) ('0' + (8 - (move.from >> 3))));
                    } else {
                        sb.append(squareName(move.from));
                    }
                }
            } else if (diagonal) {
                sb.append((char) ('a' + (move.from & 7)));
            }
            if (capture) sb.append('x');
            sb.append(squareName(move.to));
            if (move.promotion != 0) {
                sb.append('=').append(Character.toUpperCase(move.promotion));
            }
        }

        ChessPosition next = apply(move);
        if (next.inCheck(next.whiteToMove)) {
            if (next.legalMoves().isEmpty()) {
                sb.append('#');
            } else {
                sb.append('+');
            }
        }
        return sb.toString();
    }

    /** Simple, standard-notation move description for a UCI string. */
    public String describeUci(String uci) {
        Move m = parseUci(uci);
        return m == null ? uci.toUpperCase(Locale.ROOT) : toSan(m);
    }

    @Override
    public String toString() {
        return toFen();
    }
}
