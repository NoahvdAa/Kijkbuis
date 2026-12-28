package nl.noahvanderaa.kijkbuis.http.handler;

import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.auth.ApiKey;
import nl.noahvanderaa.kijkbuis.auth.SessionManager;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.http.AuthCookies;
import nl.noahvanderaa.kijkbuis.http.Requests;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;

/**
 * Base class for handlers that need a logged-in user.
 * Requests without a valid session are rejected with 401, and requests from users without the required privilege
 * with 403, before the handler is called.
 * <p>
 * Scripts can use an API key instead of a session, which can do anything its owner can.
 */
public abstract class AuthenticatedHandler implements HttpHandler {

    private static final AttachmentKey<String> SESSION_ID = AttachmentKey.create(String.class);

    protected final KijkbuisApp app;
    private final Privilege requiredPrivilege;

    public AuthenticatedHandler(@NotNull KijkbuisApp app) {
        this(app, null);
    }

    /**
     * @param app               the app
     * @param requiredPrivilege the privilege a user needs to use this handler, or null if any logged-in user may
     */
    public AuthenticatedHandler(@NotNull KijkbuisApp app, @Nullable Privilege requiredPrivilege) {
        this.app = app;
        this.requiredPrivilege = requiredPrivilege;
    }

    @Override
    public final void handleRequest(HttpServerExchange exchange) throws Exception {
        String apiKey = Requests.apiKey(exchange);
        User user = apiKey != null ? this.userOfApiKey(exchange, apiKey) : this.userOfSession(exchange);
        if (this.requiredPrivilege != null && !user.hasPrivilege(this.requiredPrivilege)) {
            throw new ApiException(StatusCodes.FORBIDDEN, "You are not allowed to do this");
        }

        this.handleRequest(user, exchange);
    }

    public abstract void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception;

    /**
     * @return the ID of the session the request was made with, see {@link SessionManager#idOf}. For an API key this is the
     * key's ID, which is never the same as a session's.
     */
    @NotNull
    protected static String sessionId(@NotNull HttpServerExchange exchange) {
        return exchange.getAttachment(SESSION_ID);
    }

    @NotNull
    private User userOfSession(@NotNull HttpServerExchange exchange) throws SQLException {
        String token = AuthCookies.read(exchange, AuthCookies.SESSION);
        User user = this.app.sessionManager().resolve(token);
        if (user == null) {
            throw new ApiException(StatusCodes.UNAUTHORIZED, "You are not logged in");
        }
        String sessionId = SessionManager.idOf(token);
        this.app.lastSeenTracker().markSeen(sessionId, user.id());
        exchange.putAttachment(SESSION_ID, sessionId);
        return user;
    }

    /**
     * Unlike with a session, this doesn't count as its owner being seen, since a script isn't them using Kijkbuis.
     */
    @NotNull
    private User userOfApiKey(@NotNull HttpServerExchange exchange, @NotNull String token) throws SQLException {
        ApiKey key = this.app.apiKeyManager().resolve(token);
        User user = key != null ? this.app.userManager().find(key.userId()) : null;
        if (user == null) {
            throw new ApiException(StatusCodes.UNAUTHORIZED, "This API key doesn't exist, or it expired");
        }
        exchange.putAttachment(SESSION_ID, key.id().toString());
        return user;
    }

}
