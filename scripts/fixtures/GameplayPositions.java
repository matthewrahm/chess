import chess.ChessBoard;
import chess.ChessGame;
import chess.ChessPiece;
import chess.ChessPosition;
import com.google.gson.Gson;
import dataaccess.DatabaseManager;
import dataaccess.sql.SqlDataAccess;
import model.GameData;

/** Seeds short endgame demonstrations only inside a rehearsal-owned catalog. */
public class GameplayPositions {
    public static void main(String[] args) throws Exception {
        try (var connection = DatabaseManager.getConnection()) {
            if (!connection.getCatalog().equals(args[0]) || !args[0].matches("chess_package_[0-9a-f]{32}")) {
                throw new IllegalStateException("Refusing to change a non-rehearsal database");
            }
        }
        var data = new SqlDataAccess();
        if (args[1].equals("read")) {
            System.out.println(new Gson().toJson(data.getGame(Integer.parseInt(args[2]))));
            return;
        }
        var game = new ChessGame();
        var board = new ChessBoard();
        if (args[1].equals("stalemate")) {
            put(board, "c6", ChessGame.TeamColor.WHITE, ChessPiece.PieceType.KING);
            put(board, "d6", ChessGame.TeamColor.WHITE, ChessPiece.PieceType.QUEEN);
            put(board, "a8", ChessGame.TeamColor.BLACK, ChessPiece.PieceType.KING);
        } else {
            put(board, "e1", ChessGame.TeamColor.WHITE, ChessPiece.PieceType.KING);
            put(board, "e8", ChessGame.TeamColor.BLACK, ChessPiece.PieceType.KING);
            boolean white = args[1].equals("white");
            var color = white ? ChessGame.TeamColor.WHITE : ChessGame.TeamColor.BLACK;
            put(board, white ? "a7" : "a2", color, ChessPiece.PieceType.PAWN);
            game.setTeamTurn(color);
        }
        game.setBoard(board);
        int id = data.createGame(args[2], game);
        data.updateGame(new GameData(id, "white", "black", args[2], game));
        System.out.println(id);
    }

    private static void put(ChessBoard board, String square, ChessGame.TeamColor color, ChessPiece.PieceType type) {
        board.addPiece(new ChessPosition(square.charAt(1) - '0', square.charAt(0) - 'a' + 1), new ChessPiece(color, type));
    }
}
