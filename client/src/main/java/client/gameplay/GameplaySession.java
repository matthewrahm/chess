package client.gameplay;

import chess.ChessGame;
import chess.ChessMove;
import client.ServerException;
import websocket.commands.MakeMoveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.ServerMessage;
import websocket.messages.NotificationMessage;
import websocket.commands.LeaveCommand;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** Tracks one game's live state; reconnects invalidate callbacks from older sockets. */
public final class GameplaySession implements AutoCloseable {
    public enum Role { WHITE, BLACK, OBSERVER }
    public enum Status { DISCONNECTED, CONNECTING, ACTIVE, CLOSED }

    /** Snapshots never expose the session's mutable board. */
    public record Snapshot(int gameID, Role role, ChessGame.TeamColor perspective, Status status, long revision, ChessGame game) {
        public Snapshot {
            game = game == null ? null : game.copy();
        }

        @Override
        public ChessGame game() {
            return game == null ? null : game.copy();
        }
    }

    /** Callbacks are serialized with session changes; handlers should only update state/output. */
    public interface Listener {
        void onMessage(Snapshot snapshot, ServerMessage message);

        void onDisconnect(Snapshot snapshot, String reason);
    }

    private final int gameID;
    private final String authToken;
    private final Role role;
    private final Listener listener;
    private final GameplayTransport.Factory factory;
    private final GameplayRequests requests = new GameplayRequests();
    private GameplayTransport transport;
    private Status status = Status.DISCONNECTED;
    private ChessGame game;
    private long generation;
    private long revision;

    public GameplaySession(int port, int gameID, String authToken, Role role, Listener listener) {
        this(gameID, authToken, role, listener, connectionFactory(port));
    }

    private static GameplayTransport.Factory connectionFactory(int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("The server port must be between 1 and 65535.");
        }
        return observer -> WebSocketCommunicator.connect(port, observer);
    }

    GameplaySession(int gameID, String authToken, Role role, Listener listener, GameplayTransport.Factory factory) {
        if (gameID <= 0 || authToken == null || authToken.isBlank()) {
            throw new IllegalArgumentException("A game ID and authentication token are required.");
        }
        this.gameID = gameID;
        this.authToken = authToken;
        this.role = Objects.requireNonNull(role);
        this.listener = Objects.requireNonNull(listener);
        this.factory = Objects.requireNonNull(factory);
    }

    public synchronized Snapshot snapshot() {
        var perspective = role == Role.BLACK ? ChessGame.TeamColor.BLACK : ChessGame.TeamColor.WHITE;
        return new Snapshot(gameID, role, perspective, status, revision, game);
    }

    public synchronized Snapshot movePosition() throws ServerException {
        requirePlayerTurn();
        return snapshot();
    }

    /** Sends against the position used for input; the server remains the final authority on legality. */
    public void makeMove(ChessMove move, long expectedRevision) throws ServerException {
        GameplayTransport connection;
        synchronized (this) {
            if (expectedRevision != revision) {
                throw new ServerException("The board changed while you entered the move. Please enter it again.");
            }
            requirePlayerTurn();
            connection = transport;
        }
        connection.send(new MakeMoveCommand(authToken, gameID, Objects.requireNonNull(move)));
    }

    private void requirePlayerTurn() throws ServerException {
        if (status != Status.ACTIVE) {
            throw new ServerException("Not connected to the game. Type reconnect first.");
        }
        if (role == Role.OBSERVER) {
            throw new ServerException("Observers cannot make moves.");
        }
        if (game.isGameOver()) {
            throw new ServerException("The game is over.");
        }
        if (!role.name().equals(game.getTeamTurn().name())) {
            throw new ServerException("It is not your turn.");
        }
    }

    public void leave() throws ServerException {
        confirmedAction(UserGameCommand.CommandType.LEAVE);
    }

    public void resign() throws ServerException {
        confirmedAction(UserGameCommand.CommandType.RESIGN);
    }

    private void confirmedAction(UserGameCommand.CommandType type) throws ServerException {
        GameplayTransport connection;
        CompletableFuture<Void> confirmation;
        synchronized (this) {
            if (status != Status.ACTIVE) {
                throw new ServerException("Not connected to the game. Type reconnect first.");
            }
            if (type == UserGameCommand.CommandType.RESIGN && (role == Role.OBSERVER || game.isGameOver())) {
                throw new ServerException(role == Role.OBSERVER ? "Observers cannot resign." : "The game is over.");
            }
            connection = transport;
            confirmation = requests.begin(type);
        }
        try {
            connection.send(type == UserGameCommand.CommandType.LEAVE
                    ? new LeaveCommand(authToken, gameID) : new UserGameCommand(type, authToken, gameID));
            requests.await(confirmation);
        } finally {
            if (!confirmation.isDone()) {
                disconnect();
            }
            requests.finish(confirmation);
        }
    }

    /** HTTP join is the caller's responsibility for players; observers connect directly. */
    public void connect() throws ServerException {
        long attempt;
        synchronized (this) {
            if (status != Status.DISCONNECTED) {
                throw new ServerException("The game session is already connecting, active, or closed.");
            }
            status = Status.CONNECTING;
            attempt = ++generation;
        }
        GameplayTransport opened = null;
        try {
            opened = factory.open(new SessionMessages(attempt));
            synchronized (this) {
                if (attempt != generation || status != Status.CONNECTING) {
                    throw new ServerException("The game connection was cancelled.");
                }
                transport = opened;
            }
            opened.send(new UserGameCommand(UserGameCommand.CommandType.CONNECT, authToken, gameID));
        } catch (ServerException exception) {
            if (opened != null) {
                opened.close();
            }
            disconnected(attempt, exception.getMessage());
            throw exception;
        }
    }

    private synchronized void disconnected(long attempt, String reason) {
        if (attempt != generation || status == Status.CLOSED || status == Status.DISCONNECTED) {
            return;
        }
        generation++;
        status = Status.DISCONNECTED;
        requests.fail(reason);
        if (transport != null) {
            transport.close();
            transport = null;
        }
        listener.onDisconnect(snapshot(), reason);
    }

    /** Cancels an attempt or closes a live socket while keeping this session available for retry. */
    public synchronized void disconnect() {
        disconnected(generation, "Game connection closed. Please reconnect.");
    }

    @Override
    public synchronized void close() {
        generation++;
        status = Status.CLOSED;
        requests.fail("Game session closed.");
        if (transport != null) {
            transport.close();
            transport = null;
        }
    }

    private final class SessionMessages implements GameplayTransport.Listener {
        private final long attempt;

        private SessionMessages(long attempt) {
            this.attempt = attempt;
        }

        @Override
        public void onMessage(ServerMessage message) {
            synchronized (GameplaySession.this) {
                if (attempt != generation || status == Status.CLOSED || status == Status.DISCONNECTED) {
                    return;
                }
                if (message instanceof LoadGameMessage loaded) {
                    game = loaded.getGame();
                    revision++;
                    status = Status.ACTIVE;
                }
                if (message instanceof NotificationMessage notice && notice.isGameOver() && game != null) {
                    game.endGame();
                    revision++;
                }
                listener.onMessage(snapshot(), message);
                requests.message(message);
                if (message instanceof ErrorMessage && status == Status.CONNECTING) {
                    disconnected(attempt, "Unable to join the live game. Please reconnect after correcting the error.");
                }
            }
        }

        @Override
        public void onDisconnect(String reason) {
            disconnected(attempt, reason);
        }

        @Override
        public void onLeaveConfirmed() {
            synchronized (GameplaySession.this) {
                if (attempt != generation) {
                    return;
                }
                status = Status.CLOSED;
                generation++;
                transport = null;
                listener.onDisconnect(snapshot(), "Left the game.");
                requests.left();
            }
        }
    }
}
