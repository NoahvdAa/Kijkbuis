package nl.noahvanderaa.kijkbuis.http.handler.session;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.http.AuthCookies;
import nl.noahvanderaa.kijkbuis.http.Requests;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;

/**
 * Signs the user out of one of their sessions, such as on a browser they lost, and stops what it's watching.
 */
public class SignOutSessionHandler extends AuthenticatedHandler {

    private static final Logger LOGGER = LogManager.getLogger(SignOutSessionHandler.class);

    public SignOutSessionHandler(@NotNull KijkbuisApp app) {
        super(app);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        String sessionId = Requests.pathParam(exchange, "session");
        // Only their own, so this can't sign anyone else out
        if (!this.app.sessionManager().delete(user.id(), sessionId)) {
            throw new ApiException(StatusCodes.NOT_FOUND, "Session not found");
        }
        // Playback URLs don't need a session, so its streams would otherwise keep going
        this.app.streamManager().stopAllOfSession(sessionId);

        if (sessionId.equals(SessionRequests.currentSessionId(exchange))) {
            AuthCookies.clearSession(exchange, this.app.config().server().secureCookies());
        } else {
            LOGGER.info("{} signed out one of their other sessions", user.username());
        }
        exchange.setStatusCode(StatusCodes.NO_CONTENT);
    }

}
