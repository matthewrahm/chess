package server.websocket;

import org.junit.jupiter.api.Test;
import service.GameplayException;
import websocket.commands.LeaveCommand;
import websocket.commands.UserGameCommand;

import static org.junit.jupiter.api.Assertions.*;

class DepartureCommandTests {
    private final GameCommandReader reader = new GameCommandReader();

    @Test
    void onlyExplicitBooleanTrueRequestsASavedDepartureClose() throws Exception {
        String base = "{\"commandType\":\"LEAVE\",\"gameID\":1,\"authToken\":\"token\"";
        assertInstanceOf(LeaveCommand.class, reader.read(base + ",\"closeAfterLeave\":true}"));
        assertEquals(UserGameCommand.class, reader.read(base + "}").getClass());
        assertEquals(UserGameCommand.class, reader.read(base + ",\"closeAfterLeave\":false}").getClass());
        for (String value : new String[]{"\"true\"", "null", "1", "{}"}) {
            assertThrows(GameplayException.class, () -> reader.read(base + ",\"closeAfterLeave\":" + value + "}"));
        }
    }
}
