package nl.noahvanderaa.kijkbuis.http.handler.session;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.undertow.server.HttpServerExchange;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.auth.Device;
import nl.noahvanderaa.kijkbuis.auth.Session;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;

/**
 * Lists where the user is logged in, so they can sign out on browsers they no longer use.
 */
public class ListSessionsHandler extends AuthenticatedHandler {

    public ListSessionsHandler(@NotNull KijkbuisApp app) {
        super(app);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        String currentId = SessionRequests.currentSessionId(exchange);

        JsonArray sessions = new JsonArray();
        for (Session session : this.app.sessionManager().listOf(user.id())) {
            Device device = session.device();
            JsonObject obj = new JsonObject();
            obj.addProperty("id", session.id());
            obj.addProperty("current", session.id().equals(currentId));
            obj.addProperty("browser", device.browser());
            obj.addProperty("os", device.os());
            obj.addProperty("createdAt", session.createdAt().toString());
            obj.addProperty("lastSeenAt", session.lastSeenAt().toString());
            obj.addProperty("expiresAt", session.expiresAt().toString());
            sessions.add(obj);
        }
        Responses.json(exchange, sessions);
    }

}
