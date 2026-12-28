package nl.noahvanderaa.kijkbuis.http.handler.apikey;

import com.google.gson.JsonArray;
import io.undertow.server.HttpServerExchange;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.auth.ApiKey;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;

/**
 * Lists the user's own API keys, without the keys themselves.
 */
public class ListOwnApiKeysHandler extends AuthenticatedHandler {

    public ListOwnApiKeysHandler(@NotNull KijkbuisApp app) {
        super(app);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        JsonArray keys = new JsonArray();
        for (ApiKey key : this.app.apiKeyManager().list(user.id())) {
            keys.add(key.serialize());
        }
        Responses.json(exchange, keys);
    }

}
