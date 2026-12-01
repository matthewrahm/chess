package client.gameplay;

import client.ServerException;
import websocket.commands.UserGameCommand.CommandType;
import websocket.messages.ErrorMessage;
import websocket.messages.NotificationMessage;
import websocket.messages.ServerMessage;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Tracks one confirmation without waiting while holding the session or socket locks. */
final class GameplayRequests {
    private CommandType type;
    private CompletableFuture<Void> pending;

    synchronized CompletableFuture<Void> begin(CommandType command) throws ServerException {
        if (pending != null) {
            throw new ServerException("Wait for the current game command to finish.");
        }
        type = command;
        pending = new CompletableFuture<>();
        return pending;
    }

    synchronized void message(ServerMessage message) {
        if (message instanceof ErrorMessage error) {
            fail(error.getErrorMessage());
        } else if (type == CommandType.RESIGN && message instanceof NotificationMessage notice && notice.isGameOver()) {
            complete();
        }
    }

    synchronized void left() {
        if (type == CommandType.LEAVE) {
            complete();
        }
    }

    synchronized void fail(String reason) {
        if (pending != null) {
            pending.completeExceptionally(new ServerException(reason));
        }
    }

    private void complete() {
        if (pending != null) {
            pending.complete(null);
        }
    }

    void await(CompletableFuture<Void> result) throws ServerException {
        try {
            result.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ServerException("Game command interrupted. Reconnect to check the saved state.", exception);
        } catch (TimeoutException exception) {
            throw new ServerException("No confirmation received. Reconnect to check the saved state.", exception);
        } catch (ExecutionException exception) {
            throw new ServerException(exception.getCause().getMessage(), exception.getCause());
        } finally {
            finish(result);
        }
    }

    synchronized void finish(CompletableFuture<Void> result) {
        if (pending == result) {
            pending = null;
            type = null;
        }
    }
}
