package ui;

import chess.ChessGame;
import chess.ChessPiece;
import chess.ChessPosition;
import client.gameplay.GameplayTransport;
import client.gameplay.WebSocketCommunicator;
import model.GameData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ServerMessage;

import static org.junit.jupiter.api.Assertions.*;

class MoveConsoleTests extends LiveGameFixture {
    @Test
    void movesFromBothConsolesUpdateBothPlayersAndObserver() throws Exception {
        try (var white = open("white"); var black = open("black"); var observer = open("observer")) {
            white.await("[BOARD] >>>");
            black.await("[BOARD] >>>");
            observer.await("[BOARD] >>>");
            white.send("move\n E2 \nE4\n");
            white.await("Turn: black.");
            black.await("Turn: black.");
            observer.await("Alice moved");
            int mark = white.mark();
            int observerMark = observer.mark();
            black.send("move\ne7\ne5\n");
            white.awaitAfter(mark, "Turn: white.");
            observer.awaitAfter(observerMark, "Bob moved");
            var game = data.getGame(id).game();
            assertNotNull(game.getBoard().getPiece(new ChessPosition(4, 5)));
            assertNotNull(game.getBoard().getPiece(new ChessPosition(5, 5)));
            assertEquals(ChessGame.TeamColor.WHITE, game.getTeamTurn());
        }
    }

    @Test
    void observerAndWrongTurnAreRejectedBeforeMovePrompts() throws Exception {
        try (var observer = open("observer"); var black = open("black")) {
            observer.await("[BOARD] >>>");
            black.await("[BOARD] >>>");
            observer.send("move\n");
            black.send("move\n");
            observer.await("Observers cannot make moves.");
            black.await("It is not your turn.");
            assertFalse(observer.text().contains("From square"));
            assertFalse(black.text().contains("From square"));
            assertEquals(new ChessGame(), data.getGame(id).game());
        }
    }

    @Test
    void invalidAndCancelledInputLeaveBoardUnchangedAndAllowRetry() throws Exception {
        try (var console = open("white")) {
            console.await("[BOARD] >>>");
            console.send("move\nz2\nmove\ne2\ni4\nmove\ncancel\nmove\ne2\ncancel\nhelp\n");
            console.await("Use a square from a1 to h8");
            console.await("move     Enter from/to squares");
            console.send("move\ne2\ne4\n");
            console.await("Turn: black.");
            var expected = new ChessGame();
            expected.makeMove(move());
            assertEquals(expected, data.getGame(id).game());
        }
    }

    @Test
    void serverRejectsIllegalMoveWithoutOptimisticBoardChange() throws Exception {
        try (var console = open("white")) {
            console.await("[BOARD] >>>");
            int mark = console.mark();
            console.send("move\ne2\ne5\n");
            console.awaitAfter(mark, "Error:");
            assertEquals(new ChessGame(), data.getGame(id).game());
            assertFalse(console.text().substring(mark).contains("Turn: black."));
            console.send("move\ne2\ne4\n");
            console.await("Turn: black.");
        }
    }

    @ParameterizedTest
    @EnumSource(value = ChessPiece.PieceType.class, names = {"QUEEN", "ROOK", "BISHOP", "KNIGHT"})
    void eachPromotionPersistsAndBroadcastsForBothColors(ChessPiece.PieceType promotion) throws Exception {
        for (var color : ChessGame.TeamColor.values()) {
            replaceGame(MoveInputTests.promotionGame(color));
            try (var console = open(color == ChessGame.TeamColor.WHITE ? "white" : "black");
                 var observer = open("observer")) {
                console.await("[BOARD] >>>");
                observer.await("[BOARD] >>>");
                int mark = observer.mark();
                boolean white = color == ChessGame.TeamColor.WHITE;
                console.send("move\n" + (white ? "a7\na8\n" : "h2\nh1\n") + promotion.name() + "\n");
                observer.awaitAfter(mark, " moved ");
                var target = white ? new ChessPosition(8, 1) : new ChessPosition(1, 8);
                assertEquals(new ChessPiece(color, promotion), data.getGame(id).game().getBoard().getPiece(target));
                assertTrue(console.text().contains("Promote to"));
            }
        }
    }

    @Test
    void boardChangeDuringDestinationPromptDoesNotSendStaleMove() throws Exception {
        try (var console = open("white"); var otherSession = WebSocketCommunicator.connect(port, quiet())) {
            console.await("[BOARD] >>>");
            console.send("move\ne2\n");
            console.await("To square");
            int updateMark = console.mark();
            otherSession.send(new UserGameCommand(UserGameCommand.CommandType.CONNECT, whiteToken, id));
            otherSession.send(new MakeMoveCommand(whiteToken, id, move()));
            console.await("Turn: black.");
            console.awaitAfter(updateMark, "To square");
            int mark = console.mark();
            console.send("e4\n");
            console.awaitAfter(mark, "The board changed while you entered the move.");
            assertFalse(console.text().substring(mark).contains("Error:"));
            var expected = new ChessGame();
            expected.makeMove(move());
            assertEquals(expected, data.getGame(id).game());
        }
    }

    @Test
    void boardChangeDuringPromotionDoesNotOverwriteAnotherSessionsPromotion() throws Exception {
        replaceGame(MoveInputTests.promotionGame(ChessGame.TeamColor.WHITE));
        try (var console = open("white"); var otherSession = WebSocketCommunicator.connect(port, quiet())) {
            console.await("[BOARD] >>>");
            console.send("move\na7\na8\n");
            console.await("Promote to");
            otherSession.send(new UserGameCommand(UserGameCommand.CommandType.CONNECT, whiteToken, id));
            var move = new chess.ChessMove(new ChessPosition(7, 1), new ChessPosition(8, 1), ChessPiece.PieceType.QUEEN);
            otherSession.send(new MakeMoveCommand(whiteToken, id, move));
            console.await("Turn: black.");
            console.send("knight\n");
            console.await("The board changed while you entered the move.");
            assertEquals(ChessPiece.PieceType.QUEEN, data.getGame(id).game().getBoard().getPiece(new ChessPosition(8, 1)).getPieceType());
        }
    }

    @Test
    void disconnectWhileEnteringMoveRequiresReconnect() throws Exception {
        try (var console = open("white")) {
            console.await("[BOARD] >>>");
            console.send("move\ne2\n");
            console.await("To square");
            server.stop();
            console.await("Type reconnect to reload");
            console.send("e4\n");
            console.await("Not connected to the game.");
            assertEquals(new ChessGame(), data.getGame(id).game());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"move\n", "move\ne2\n"})
    void eofDuringInputSendsNoMove(String commands) throws Exception {
        try (var console = open("white")) {
            console.await("[BOARD] >>>");
            console.send(commands);
            console.await(commands.equals("move\n") ? "From square" : "To square");
        }
        assertEquals(new ChessGame(), data.getGame(id).game());
    }

    @Test
    void invalidOrCancelledPromotionKeepsPawnAndAllowsAnotherCommand() throws Exception {
        replaceGame(MoveInputTests.promotionGame(ChessGame.TeamColor.WHITE));
        try (var console = open("white")) {
            console.await("[BOARD] >>>");
            console.send("move\na7\na8\nking\n");
            console.await("Choose queen, rook, bishop, or knight.");
            assertEquals(ChessPiece.PieceType.PAWN, data.getGame(id).game().getBoard().getPiece(new ChessPosition(7, 1)).getPieceType());
            console.send("move\na7\na8\ncancel\nmove\na7\na8\nn\n");
            console.await("Turn: black.");
            assertEquals(ChessPiece.PieceType.KNIGHT, data.getGame(id).game().getBoard().getPiece(new ChessPosition(8, 1)).getPieceType());
        }
    }

    private void replaceGame(ChessGame game) throws Exception {
        var saved = data.getGame(id);
        data.updateGame(new GameData(id, saved.whiteUsername(), saved.blackUsername(), saved.gameName(), game));
    }

    private GameplayTransport.Listener quiet() {
        return new GameplayTransport.Listener() {
            public void onMessage(ServerMessage message) { }
            public void onDisconnect(String reason) { }
        };
    }
}
