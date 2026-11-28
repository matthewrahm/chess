package ui;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPosition;

import java.util.Locale;
import java.util.function.Function;

/** Translates algebraic squares and explicit promotion choices into shared chess types. */
final class MoveInput {
    private final Function<String, String> read;

    MoveInput(Function<String, String> read) {
        this.read = read;
    }

    ChessMove readMove(ChessGame game) {
        var from = square("From square (e.g. e2, or cancel): ");
        if (from == null) {
            return null;
        }
        var piece = game.getBoard().getPiece(from);
        if (piece == null) {
            throw new IllegalArgumentException("There is no piece on that square.");
        }
        if (piece.getTeamColor() != game.getTeamTurn()) {
            throw new IllegalArgumentException("Choose one of your own pieces.");
        }
        var to = square("To square (e.g. e4, or cancel): ");
        if (to == null) {
            return null;
        }
        ChessPiece.PieceType promotion = null;
        if (piece.getPieceType() == ChessPiece.PieceType.PAWN && (to.getRow() == 1 || to.getRow() == 8)) {
            String choice = value("Promote to (queen/rook/bishop/knight, or cancel): ");
            if (choice == null) {
                return null;
            }
            promotion = switch (choice) {
                case "queen", "q" -> ChessPiece.PieceType.QUEEN;
                case "rook", "r" -> ChessPiece.PieceType.ROOK;
                case "bishop", "b" -> ChessPiece.PieceType.BISHOP;
                case "knight", "n" -> ChessPiece.PieceType.KNIGHT;
                default -> throw new IllegalArgumentException("Choose queen, rook, bishop, or knight.");
            };
        }
        return new ChessMove(from, to, promotion);
    }

    private ChessPosition square(String prompt) {
        String value = value(prompt);
        if (value == null) {
            return null;
        }
        if (!value.matches("[a-h][1-8]")) {
            throw new IllegalArgumentException("Use a square from a1 to h8, such as e2.");
        }
        return new ChessPosition(value.charAt(1) - '0', value.charAt(0) - 'a' + 1);
    }

    private String value(String prompt) {
        String text = read.apply(prompt);
        if (text == null || text.trim().equalsIgnoreCase("cancel")) {
            return null;
        }
        return text.trim().toLowerCase(Locale.ROOT);
    }
}
