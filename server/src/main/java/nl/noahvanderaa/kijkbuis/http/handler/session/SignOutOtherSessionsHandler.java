package nl.noahvanderaa.kijkbuis.http.handler.session;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Signs the user out everywhere but in the browser they're using, and stops what those other sessions are watching.
 */
public class SignOutOtherSessionsHandler extends AuthenticatedHandler {

    private static final Logger LOGGER = LogManager.getLogger(SignOutOtherSessionsHandler.class);

    public SignOutOtherSessionsHandler(@NotNull KijkbuisApp app) {
        super(app);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        List<String> removed = this.app.sessionManager().deleteAllOfExcept(user.id(), SessionRequests.currentSessionId(exchange));
        // Playback URLs don't need a session, so their streams would otherwise keep going
        for (String sessionId : removed) {
            this.app.streamManager().stopAllOfSession(sessionId);
        }

        if (!removed.isEmpty()) {
            LOGGER.info("{} signed out of {} other sessions", user.username(), removed.size());
        }
        exchange.setStatusCode(StatusCodes.NO_CONTENT);
    }

}
