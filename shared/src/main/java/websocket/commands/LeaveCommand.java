package websocket.commands;

/** Requests a normal socket close after the departure is successfully persisted. */
public final class LeaveCommand extends UserGameCommand {
    public static final String CLOSE_REASON = "Game departure saved";
    private final boolean closeAfterLeave = true;

    public LeaveCommand(String authToken, Integer gameID) {
        super(CommandType.LEAVE, authToken, gameID);
    }
}
