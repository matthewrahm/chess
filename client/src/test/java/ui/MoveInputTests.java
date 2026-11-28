package ui;

import chess.ChessBoard;
import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPiece;
import chess.ChessPosition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MoveInputTests {
    @Test
    void algebraicCoordinatesRemainAbsoluteForEitherColor() {
        var game = new ChessGame();
        assertEquals(new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null),
                input(" E2 ", "e4").readMove(game));
        game.setTeamTurn(ChessGame.TeamColor.BLACK);
        assertEquals(new ChessMove(new ChessPosition(7, 8), new ChessPosition(5, 8), null),
                input("h7", "H5").readMove(game));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a0", "a9", "i2", "2e", "e22", "e2 e4", "e-2", "é2"})
    void rejectsInvalidSquares(String square) {
        assertThrows(IllegalArgumentException.class, () -> input(square).readMove(new ChessGame()));
        assertThrows(IllegalArgumentException.class, () -> input("e2", square).readMove(new ChessGame()));
    }

    @Test
    void emptyOrOpponentsSquareCannotStartMove() {
        assertThrows(IllegalArgumentException.class, () -> input("e4").readMove(new ChessGame()));
        assertThrows(IllegalArgumentException.class, () -> input("e7").readMove(new ChessGame()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"queen", "rook", "bishop", "knight", "q", "r", "b", "n"})
    void supportsAllPromotionNamesAndAbbreviationsForBothColors(String choice) {
        var type = switch (choice.charAt(0)) {
            case 'q' -> ChessPiece.PieceType.QUEEN;
            case 'r' -> ChessPiece.PieceType.ROOK;
            case 'b' -> ChessPiece.PieceType.BISHOP;
            default -> ChessPiece.PieceType.KNIGHT;
        };
        for (var color : ChessGame.TeamColor.values()) {
            var game = promotionGame(color);
            boolean white = color == ChessGame.TeamColor.WHITE;
            var move = input(white ? "a7" : "h2", white ? "a8" : "h1", " " + choice.toUpperCase() + " ").readMove(game);
            assertEquals(type, move.getPromotionPiece());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"king", "pawn", "k", "", "unicorn"})
    void rejectsUnsupportedPromotions(String choice) {
        assertThrows(IllegalArgumentException.class,
                () -> input("a7", "a8", choice).readMove(promotionGame(ChessGame.TeamColor.WHITE)));
    }

    @Test
    void cancellationAndEofAtEveryPromptReturnNoMove() {
        for (String cancel : Arrays.asList("cancel", " CANCEL ", null)) {
            assertNull(input(cancel).readMove(new ChessGame()));
            assertNull(input("e2", cancel).readMove(new ChessGame()));
            assertNull(input("a7", "a8", cancel).readMove(promotionGame(ChessGame.TeamColor.WHITE)));
        }
    }

    static ChessGame promotionGame(ChessGame.TeamColor color) {
        var game = new ChessGame();
        var board = new ChessBoard();
        board.addPiece(new ChessPosition(1, 1), new ChessPiece(ChessGame.TeamColor.WHITE, ChessPiece.PieceType.KING));
        board.addPiece(new ChessPosition(8, 8), new ChessPiece(ChessGame.TeamColor.BLACK, ChessPiece.PieceType.KING));
        var pawn = color == ChessGame.TeamColor.WHITE ? new ChessPosition(7, 1) : new ChessPosition(2, 8);
        board.addPiece(pawn, new ChessPiece(color, ChessPiece.PieceType.PAWN));
        game.setBoard(board);
        game.setTeamTurn(color);
        return game;
    }

    private MoveInput input(String... values) {
        List<String> remaining = new ArrayList<>(Arrays.asList(values));
        return new MoveInput(prompt -> {
            assertFalse(remaining.isEmpty(), "Unexpected extra prompt: " + prompt);
            return remaining.removeFirst();
        });
    }
}
