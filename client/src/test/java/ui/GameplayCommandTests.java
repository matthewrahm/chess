package ui;

import chess.ChessGame;
import chess.ChessPosition;
import client.ServerFacade;
import dataaccess.DataAccessException;
import dataaccess.MemoryDataAccess;
import model.GameData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class GameplayCommandTests extends LiveGameFixture {
    @ParameterizedTest
    @ValueSource(strings = {"white", "black", "observer"})
    void leaveReturnsToLobbyNotifiesOthersAndReleasesOnlyTheDepartingSeat(String role) throws Exception {
        try (var departing = open(role); var observer = open("observer")) {
            departing.await("[BOARD] >>>");
            observer.await("[BOARD] >>>");
            departing.send("leave\n");
            departing.await("Left the game. Returned to the lobby.");
            observer.await((role.equals("white") ? "Alice" : role.equals("black") ? "Bob" : "Viewer") + " left the game.");
            var saved = data.getGame(id);
            assertEquals(role.equals("white") ? null : "Alice", saved.whiteUsername());
            assertEquals(role.equals("black") ? null : "Bob", saved.blackUsername());
            assertEquals(new ChessGame(), saved.game());
            departing.send(role.equals("observer") ? "observe\n1\n" : "play\n1\n" + role + "\n");
            departing.awaitAfter(departing.text().indexOf("Left the game."), "[BOARD] >>>");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"white", "black"})
    void confirmedResignationOnEitherTurnEndsAllViewsButKeepsSeats(String role) throws Exception {
        try (var player = open(role); var observer = open("observer")) {
            player.await("[BOARD] >>>");
            observer.await("[BOARD] >>>");
            player.send("resign\nno\n");
            player.await("Resignation cancelled.");
            assertFalse(data.getGame(id).game().isGameOver());
            player.send("resign\nYES\n");
            String notice = (role.equals("white") ? "Alice" : "Bob") + " resigned. Game over.";
            player.await(notice);
            observer.await(notice);
            assertTrue(data.getGame(id).game().isGameOver());
            assertEquals("Alice", data.getGame(id).whiteUsername());
            assertEquals("Bob", data.getGame(id).blackUsername());
            player.send("redraw\nmove\n");
            player.await("Game over.");
            player.await("The game is over.");
            assertFalse(player.text().contains("From square"));
            observer.send("redraw\n");
            observer.await("Game over.");
            player.send("leave\n");
            player.await("Left the game. Returned to the lobby.");
            assertTrue(data.getGame(id).game().isGameOver());
        }
    }

    @Test
    void observerCannotResignAndCancelledOrInvalidHighlightsAreHarmless() throws Exception {
        try (var observer = open("observer")) {
            observer.await("[BOARD] >>>");
            observer.send("resign\nhighlight\nz9\nhighlight\ne4\nhighlight\ncancel\nhelp\n");
            observer.await("Observers cannot resign.");
            observer.await("Use a square from a1 to h8");
            observer.await("There is no piece on that square");
            assertFalse(observer.text().contains("Resign this game?"));
            assertEquals(new ChessGame(), data.getGame(id).game());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"white", "black", "observer"})
    void highlightsEitherTeamsPiecesRegardlessOfTurnWithoutBroadcasting(String role) throws Exception {
        try (var player = open(role); var observer = open("observer")) {
            player.await("[BOARD] >>>");
            observer.await("[BOARD] >>>");
            int observerMark = observer.mark();
            int mark = player.mark();
            player.send("highlight\ne7\n");
            player.awaitAfter(mark, "Yellow: selected piece");
            player.awaitAfter(mark, "[BOARD] >>>");
            String shown = player.text().substring(mark);
            assertTrue(shown.contains(EscapeSequences.SET_BG_COLOR_YELLOW));
            assertTrue(shown.contains(EscapeSequences.SET_BG_COLOR_GREEN));
            assertEquals(1, occurrences(shown, EscapeSequences.SET_BG_COLOR_YELLOW));
            assertEquals(2, occurrences(shown, EscapeSequences.SET_BG_COLOR_GREEN));
            player.send("highlight\ne2\nredraw\n");
            player.awaitAfter(player.text().indexOf("Yellow: selected piece"), "Piece square to highlight");
            observer.send("help\n");
            observer.awaitAfter(observerMark, "highlight Show legal moves");
            assertFalse(observer.text().substring(observerMark).contains(EscapeSequences.SET_BG_COLOR_GREEN));
            assertEquals(new ChessGame(), data.getGame(id).game());
        }
    }

    @Test
    void failedLeaveAndResignationRemainInGameAndCanBeRetried() throws Exception {
        server.stop();
        var failing = new FailingStore();
        data = failing;
        server = new server.Server(data);
        server.run(port);
        var http = new ServerFacade(port);
        var user = http.register("Alice", "secret", "a@example.com");
        id = http.createGame(user.authToken(), "Practice").gameID();
        http.joinGame(user.authToken(), "WHITE", id);
        try (var player = open("white")) {
            player.await("[BOARD] >>>");
            failing.fail = true;
            player.send("leave\n");
            player.await("Error: Unable to process game command");
            assertFalse(player.text().contains("Left the game. Returned"));
            assertEquals("Alice", data.getGame(id).whiteUsername());
            int mark = player.mark();
            player.send("resign\nyes\n");
            player.awaitAfter(mark, "Error: Unable to process game command");
            assertFalse(data.getGame(id).game().isGameOver());
            failing.fail = false;
            player.send("leave\n");
            player.await("Left the game. Returned to the lobby.");
            assertNull(data.getGame(id).whiteUsername());
        }
    }

    private int occurrences(String text, String value) {
        return text.split(java.util.regex.Pattern.quote(value), -1).length - 1;
    }

    private static final class FailingStore extends MemoryDataAccess {
        private volatile boolean fail;

        @Override
        public synchronized void updateGame(GameData game) throws DataAccessException {
            if (fail) {
                throw new DataAccessException("private database details");
            }
            super.updateGame(game);
        }
    }
}
