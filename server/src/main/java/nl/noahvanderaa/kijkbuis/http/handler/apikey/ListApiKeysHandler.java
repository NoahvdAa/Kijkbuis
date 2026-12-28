package nl.noahvanderaa.kijkbuis.http.handler.apikey;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.undertow.server.HttpServerExchange;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.auth.ApiKey;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;

/**
 * Lists everyone's API keys with whose they are, for admins. They can't see the keys themselves either.
 */
public class ListApiKeysHandler extends AuthenticatedHandler {

    public ListApiKeysHandler(@NotNull KijkbuisApp app) {
        super(app, Privilege.ADMIN);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        JsonArray keys = new JsonArray();
        for (ApiKey key : this.app.apiKeyManager().list(null)) {
            JsonObject obj = key.serialize();
            obj.addProperty("userId", key.userId().toString());
            keys.add(obj);
        }
        Responses.json(exchange, keys);
    }

}
