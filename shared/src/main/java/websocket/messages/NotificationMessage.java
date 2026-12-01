package websocket.messages;

/** A human-readable game event for players and observers. */
public final class NotificationMessage extends ServerMessage {
    private final String message;
    private final Boolean gameOver;

    public NotificationMessage(String message) {
        this(message, false);
    }

    public NotificationMessage(String message, boolean gameOver) {
        super(ServerMessageType.NOTIFICATION);
        this.message = message;
        this.gameOver = gameOver ? Boolean.TRUE : null;
    }

    public String getMessage() {
        return message;
    }

    public boolean isGameOver() {
        return Boolean.TRUE.equals(gameOver);
    }
}
