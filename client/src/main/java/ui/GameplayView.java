package ui;

import client.ServerException;
import client.ServerFacade;
import client.gameplay.GameplaySession;
import chess.ChessPosition;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.io.PrintStream;
import java.util.Locale;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Renders live snapshots while keeping socket callbacks separate from console commands. */
final class GameplayView implements GameplaySession.Listener, AutoCloseable {
    private final GameplaySession session;
    private final ConsoleInput input;
    private final PrintStream output;
    private volatile GameplaySession.Snapshot current;
    private volatile CompletableFuture<Void> ready = new CompletableFuture<>();
    private volatile boolean closed;
    private volatile boolean leaving;
    private volatile ChessPosition selected;

    GameplayView(ServerFacade server, int gameID, String token, GameplaySession.Role role,
                 ConsoleInput input, PrintStream output) throws ServerException {
        this.input = input;
        this.output = output;
        session = server.gameplay(gameID, token, role, this);
        current = session.snapshot();
    }

    void connect() throws ServerException {
        if (current.status() == GameplaySession.Status.ACTIVE) {
            throw new ServerException("Already connected to this game.");
        }
        ready = new CompletableFuture<>();
        try {
            session.connect();
            ready.get(5, TimeUnit.SECONDS);
        } catch (Exception exception) {
            session.disconnect();
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new ServerException("Unable to load the live game. Type reconnect to retry, or disconnect for the lobby.", exception);
        }
    }

    String prompt() {
        return current.status() == GameplaySession.Status.ACTIVE ? "[BOARD] >>> " : "[DISCONNECTED] >>> ";
    }

    void redraw() {
        var snapshot = current;
        input.showEvent(output, () -> draw(snapshot));
    }

    void move(Function<String, String> read) throws ServerException {
        var position = session.movePosition();
        try {
            var move = new MoveInput(read).readMove(position.game());
            if (move != null) {
                session.makeMove(move, position.revision());
            }
        } catch (IllegalArgumentException exception) {
            throw new ServerException(exception.getMessage(), exception);
        }
    }

    void highlight(Function<String, String> read) throws ServerException {
        try {
            var position = SquareInput.parse(read.apply("Piece square to highlight (or cancel): "));
            if (position == null) {
                return;
            }
            var game = current.game();
            if (game == null || game.getBoard().getPiece(position) == null) {
                throw new ServerException("There is no piece on that square in the received board.");
            }
            selected = position;
            redraw();
        } catch (IllegalArgumentException exception) {
            throw new ServerException(exception.getMessage(), exception);
        }
    }

    void resign(Function<String, String> read) throws ServerException {
        var snapshot = session.snapshot();
        if (snapshot.role() == GameplaySession.Role.OBSERVER) {
            throw new ServerException("Observers cannot resign.");
        }
        if (snapshot.status() != GameplaySession.Status.ACTIVE || snapshot.game().isGameOver()) {
            throw new ServerException("Resignation requires a connected, unfinished game.");
        }
        String answer = read.apply("Resign this game? (yes/no): ");
        if (answer != null && (answer.trim().equalsIgnoreCase("yes") || answer.trim().equalsIgnoreCase("y"))) {
            session.resign();
        } else {
            output.println("Resignation cancelled.");
        }
    }

    void leave() throws ServerException {
        leaving = true;
        try {
            session.leave();
        } finally {
            leaving = false;
        }
    }

    private void draw(GameplaySession.Snapshot snapshot) {
        if (snapshot.game() == null) {
            output.println("No game state received. Type reconnect to try again.");
            return;
        }
        if (snapshot.status() != GameplaySession.Status.ACTIVE) {
            output.println("Disconnected: showing the last received position.");
        }
        var game = snapshot.game();
        output.println("Current position. White pieces: uppercase. Black pieces: lowercase.");
        output.println(game.isGameOver() ? "Game over." : "Turn: " + game.getTeamTurn().name().toLowerCase(Locale.ROOT) + ".");
        var square = selected;
        var moves = square == null ? null : game.validMoves(square);
        var destinations = new HashSet<ChessPosition>();
        if (moves != null) {
            moves.forEach(move -> destinations.add(move.getEndPosition()));
            output.println("Yellow: selected piece. Green: legal destinations (local only).");
        }
        output.print(new BoardRenderer().render(game.getBoard(), snapshot.perspective(), square, destinations));
    }

    @Override
    public void onMessage(GameplaySession.Snapshot snapshot, ServerMessage message) {
        if (closed) {
            return;
        }
        current = snapshot;
        input.showEvent(output, () -> {
            if (closed) {
                return;
            }
            if (message instanceof LoadGameMessage) {
                selected = null;
                draw(snapshot);
            } else if (message instanceof NotificationMessage notification) {
                output.println(DisplayText.singleLine(notification.getMessage()));
            } else if (message instanceof ErrorMessage error) {
                output.println(DisplayText.singleLine(error.getErrorMessage()));
            }
        });
        if (message instanceof LoadGameMessage) {
            ready.complete(null);
        }
    }

    @Override
    public void onDisconnect(GameplaySession.Snapshot snapshot, String reason) {
        boolean wasActive = current.status() == GameplaySession.Status.ACTIVE;
        current = snapshot;
        ready.completeExceptionally(new ServerException(reason));
        if (!closed && !leaving && wasActive) {
            input.showEvent(output, () -> {
                if (!closed) {
                    output.println(DisplayText.singleLine(reason));
                    output.println("Type reconnect to reload this game, or disconnect for the lobby. Your seat is retained.");
                }
            });
        }
    }

    @Override
    public void close() {
        closed = true;
        session.close();
    }
}
