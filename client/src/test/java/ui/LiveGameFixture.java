package ui;

import chess.ChessMove;
import chess.ChessPosition;
import client.ServerFacade;
import dataaccess.MemoryDataAccess;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import server.Server;

/** In-memory server with two seated players and an observer account. */
abstract class LiveGameFixture {
    protected MemoryDataAccess data;
    protected Server server;
    protected int port;
    protected int id;
    protected String whiteToken;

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

    protected LiveConsoleHarness open(String role) throws Exception {
        var console = new LiveConsoleHarness(port);
        String user = role.equals("white") ? "Alice" : role.equals("black") ? "Bob" : "Viewer";
        console.send("login\n" + user + "\nsecret\n" + (role.equals("observer") ? "observe\n1\n" : "play\n1\n" + role + "\n"));
        return console;
    }

    protected ChessMove move() {
        return new ChessMove(new ChessPosition(2, 5), new ChessPosition(4, 5), null);
    }

}
