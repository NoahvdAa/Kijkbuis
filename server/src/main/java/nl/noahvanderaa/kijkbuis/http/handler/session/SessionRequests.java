package nl.noahvanderaa.kijkbuis.http.handler.session;

import io.undertow.server.HttpServerExchange;
import nl.noahvanderaa.kijkbuis.auth.SessionManager;
import nl.noahvanderaa.kijkbuis.http.AuthCookies;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

final class SessionRequests {

    private SessionRequests() {
    }

    /**
     * @return the ID of the session the request was made with, which an {@link nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler} made sure of
     */
    @NotNull
    static String currentSessionId(@NotNull HttpServerExchange exchange) {
        return SessionManager.idOf(Objects.requireNonNull(AuthCookies.read(exchange, AuthCookies.SESSION)));
    }

}
