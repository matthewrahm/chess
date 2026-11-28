package ui;

import chess.ChessGame;
import chess.ChessMove;
import chess.ChessPosition;
import client.ServerFacade;
import client.gameplay.GameplayTransport;
import client.gameplay.WebSocketCommunicator;
import com.google.gson.Gson;
import dataaccess.MemoryDataAccess;
import io.javalin.Javalin;
import model.GameData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import server.Server;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ServerMessage;

import static org.junit.jupiter.api.Assertions.*;

class LiveConsoleTests {
    private MemoryDataAccess data;
    private Server server;
    private int port;
    private int id;
    private String whiteToken;

    @BeforeEach
    void start() throws Exception {
        data = new MemoryDataAccess();
        server = new Server(data);
        port = server.run(0);
        var http = new ServerFacade(port);
        var white = http.register("Alice", "secret", "a@example.com");
        whiteToken = white.authToken();
        var black = http.register("Bob", "secret", "b@example.com");
        http.register("Viewer", "secret", "v@example.com");
        id = http.createGame(whiteToken, "Practice").gameID();
        http.joinGame(whiteToken, "WHITE", id);
        http.joinGame(black.authToken(), "BLACK", id);
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @ParameterizedTest
    @ValueSource(strings = {"white", "black", "observer"})
    void loadsSavedPositionWithCorrectPerspectiveAndRedraw(String role) throws Exception {
        var saved = data.getGame(id);
        var game = saved.game();
        game.makeMove(move());
        data.updateGame(new GameData(id, saved.whiteUsername(), saved.blackUsername(), saved.gameName(), game));
        try (var console = open(role)) {
            var perspective = role.equals("black") ? ChessGame.TeamColor.BLACK : ChessGame.TeamColor.WHITE;
            String board = new BoardRenderer().render(game.getBoard(), perspective);
            console.await("[BOARD] >>>");
            assertTrue(console.text().contains(board));
            assertTrue(console.text().contains("Turn: black."));
            int mark = console.mark();
            console.send("redraw\n");
            console.awaitAfter(mark, board);
            console.send("back\n");
            console.await("Returned to the lobby.");
            assertEquals("Alice", data.getGame(id).whiteUsername());
            assertEquals("Bob", data.getGame(id).blackUsername());
        }
    }

    @Test
    void twoPlayersAndObserverRedrawAutomaticallyWhileWaitingForInput() throws Exception {
        try (var white = open("white"); var black = open("black"); var observer = open("observer")) {
            white.await("[BOARD] >>>");
            black.await("[BOARD] >>>");
            observer.await("[BOARD] >>>");
            try (var sender = WebSocketCommunicator.connect(port, quietListener())) {
                sender.send(new UserGameCommand(UserGameCommand.CommandType.CONNECT, whiteToken, id));
                sender.send(new MakeMoveCommand(whiteToken, id, move()));
                white.await("Turn: black.");
                black.await("Turn: black.");
                observer.await("Turn: black.");
                var game = data.getGame(id).game();
                assertTrue(white.text().contains(new BoardRenderer().render(game.getBoard(), ChessGame.TeamColor.WHITE)));
                assertTrue(black.text().contains(new BoardRenderer().render(game.getBoard(), ChessGame.TeamColor.BLACK)));
                observer.await("Alice moved");
            }
        }
    }

    @Test
    void connectionLossCanReconnectToCurrentStateWithoutAnotherJoin() throws Exception {
        try (var console = open("white")) {
            console.await("[BOARD] >>>");
            server.stop();
            console.await("Type reconnect to reload this game");
            var saved = data.getGame(id);
            var game = saved.game();
            game.makeMove(move());
            data.updateGame(new GameData(id, saved.whiteUsername(), saved.blackUsername(), saved.gameName(), game));
            server = new Server(data);
            server.run(port);
            int mark = console.mark();
            console.send("reconnect\n");
            console.awaitAfter(mark, "Turn: black.");
            console.awaitAfter(mark, "[BOARD] >>>");
            assertEquals("Alice", data.getGame(id).whiteUsername());
            assertFalse(console.text().contains("That seat is already taken"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedSocketAfterHttpJoinRetainsSeatAndReconnectNeedsNoHttpJoin(boolean silent) throws Exception {
        server.stop();
        var joins = new java.util.concurrent.atomic.AtomicInteger();
        var allowSocket = new java.util.concurrent.atomic.AtomicBoolean();
        var app = Javalin.create();
        app.post("/session", ctx -> ctx.result(new Gson().toJson(java.util.Map.of("username", "Alice", "authToken", "token"))));
        app.get("/game", ctx -> ctx.result(new Gson().toJson(java.util.Map.of("games", java.util.List.of(
                java.util.Map.of("gameID", 17, "gameName", "Practice"))))));
        app.put("/game", ctx -> { joins.incrementAndGet(); ctx.result("{}"); });
        app.ws("/ws", ws -> ws.onMessage(ctx -> {
            if (allowSocket.get()) {
                ctx.send(new Gson().toJson(new websocket.messages.LoadGameMessage(new ChessGame())));
            } else if (!silent) {
                ctx.closeSession();
            }
        }));
        app.start(port);
        try (var console = open("white")) {
            console.await("Unable to load the live game.");
            console.await("[DISCONNECTED] >>>");
            assertFalse(console.text().contains("Current position."));
            allowSocket.set(true);
            console.send("reconnect\n");
            console.await("[BOARD] >>>");
            assertEquals(1, joins.get());
        } finally {
            app.stop();
        }
    }

    @Test
    void sanitizesRemoteNoticesAndNoOldGameOutputAppearsAfterBack() throws Exception {
        try (var console = open("observer")) {
            console.await("[BOARD] >>>");
            data.createAuth(new model.AuthData("control-token", "Other\u001b[2J\nname"));
            try (var sender = WebSocketCommunicator.connect(port, quietListener())) {
                sender.send(new UserGameCommand(UserGameCommand.CommandType.CONNECT, "control-token", id));
                console.await("Other [2J name");
                assertFalse(console.text().contains("\u001b[2J"));
                console.send("back\n");
                console.await("Returned to the lobby.");
                int mark = console.mark();
                sender.send(new UserGameCommand(UserGameCommand.CommandType.LEAVE, "control-token", id));
                console.send("help\nquit\n");
                console.await("Goodbye!");
                assertFalse(console.text().substring(mark).contains("Other"));
                assertFalse(console.text().substring(mark).contains("Current position."));
            }
        }
    }

    private LiveConsoleHarness open(String role) throws Exception {
        var console = new LiveConsoleHarness(port);
        String user = role.equals("white") ? "Alice" : role.equals("black") ? "Bob" : "Viewer";
        console.send("login\n" + user + "\nsecret\n" + (role.equals("observer") ? "observe\n1\n" : "play\n1\n" + role + "\n"));
        return console;
    }

    private ChessMove move() {
        return new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);
    }

    private GameplayTransport.Listener quietListener() {
        return new GameplayTransport.Listener() {
            public void onMessage(ServerMessage message) { }
            public void onDisconnect(String reason) { }
        };
    }
}
