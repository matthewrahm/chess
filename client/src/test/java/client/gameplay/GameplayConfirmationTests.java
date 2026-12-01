package client.gameplay;

import chess.ChessGame;
import client.ServerException;
import org.junit.jupiter.api.Test;
import websocket.commands.LeaveCommand;
import websocket.commands.UserGameCommand;
import websocket.messages.ErrorMessage;
import websocket.messages.LoadGameMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class GameplayConfirmationTests {
    @Test
    void ordinaryDisconnectCannotConfirmDeparture() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.reply = listener -> listener.onDisconnect("Server stopped");
            assertThrows(ServerException.class, fixture.session::leave);
            assertEquals(GameplaySession.Status.DISCONNECTED, fixture.session.snapshot().status());
            assertInstanceOf(LeaveCommand.class, fixture.sent);
        }
    }

    @Test
    void missingAcknowledgmentTimesOutAndDisconnectsInsteadOfClaimingSuccess() throws Exception {
        try (var fixture = new Fixture()) {
            var error = assertThrows(ServerException.class, fixture.session::leave);
            assertTrue(error.getMessage().contains("No confirmation"));
            assertEquals(GameplaySession.Status.DISCONNECTED, fixture.session.snapshot().status());
            assertTrue(fixture.closed);
        }
    }

    @Test
    void rejectedDepartureRetainsActiveStateForSuccessfulRetry() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.reply = listener -> listener.onMessage(new ErrorMessage("Save failed"));
            assertThrows(ServerException.class, fixture.session::leave);
            assertEquals(GameplaySession.Status.ACTIVE, fixture.session.snapshot().status());
            fixture.reply = GameplayTransport.Listener::onLeaveConfirmed;
            fixture.session.leave();
            assertEquals(GameplaySession.Status.CLOSED, fixture.session.snapshot().status());
        }
    }

    @Test
    void rejectedResignationDoesNotEndGameButConfirmedResignationDoes() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.reply = listener -> listener.onMessage(new ErrorMessage("Save failed"));
            assertThrows(ServerException.class, fixture.session::resign);
            assertFalse(fixture.session.snapshot().game().isGameOver());
            fixture.reply = listener -> listener.onMessage(new NotificationMessage("Alice resigned.", true));
            fixture.session.resign();
            assertEquals(UserGameCommand.CommandType.RESIGN, fixture.sent.getCommandType());
            assertTrue(fixture.session.snapshot().game().isGameOver());
            assertEquals(GameplaySession.Status.ACTIVE, fixture.session.snapshot().status());
        }
    }

    @Test
    void notificationTextDoesNotControlEndStateAndOldCloseCannotEndNewSession() throws Exception {
        try (var fixture = new Fixture()) {
            var old = fixture.listener;
            old.onMessage(new NotificationMessage("A user named Game over. connected"));
            assertFalse(fixture.session.snapshot().game().isGameOver());
            fixture.session.disconnect();
            fixture.session.connect();
            old.onLeaveConfirmed();
            assertEquals(GameplaySession.Status.ACTIVE, fixture.session.snapshot().status());
        }
    }

    private static class Fixture implements AutoCloseable, GameplaySession.Listener, GameplayTransport {
        private GameplayTransport.Listener listener;
        private Consumer<GameplayTransport.Listener> reply = ignored -> { };
        private UserGameCommand sent;
        private boolean closed;
        private final GameplaySession session;

        Fixture() throws ServerException {
            session = new GameplaySession(1, "token", GameplaySession.Role.WHITE, this, callback -> {
                listener = callback;
                return this;
            });
            session.connect();
        }

        public void send(UserGameCommand command) {
            sent = command;
            if (command.getCommandType() == UserGameCommand.CommandType.CONNECT) {
                listener.onMessage(new LoadGameMessage(new ChessGame()));
            } else {
                reply.accept(listener);
            }
        }

        public void onMessage(GameplaySession.Snapshot snapshot, ServerMessage message) { }
        public void onDisconnect(GameplaySession.Snapshot snapshot, String reason) { }
        public void close() { closed = true; }
    }
}
