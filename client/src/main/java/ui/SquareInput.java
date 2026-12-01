package ui;

import chess.ChessPosition;
import java.util.Locale;

/** Algebraic coordinates are absolute, even when the board is viewed from Black's side. */
final class SquareInput {
    private SquareInput() { }

    static ChessPosition parse(String text) {
        if (text == null || text.trim().equalsIgnoreCase("cancel")) {
            return null;
        }
        String value = text.trim().toLowerCase(Locale.ROOT);
        if (!value.matches("[a-h][1-8]")) {
            throw new IllegalArgumentException("Use a square from a1 to h8, such as e2.");
        }
        return new ChessPosition(value.charAt(1) - '0', value.charAt(0) - 'a' + 1);
    }
}
