package nl.noahvanderaa.kijkbuis.http.handler.plugin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.http.Requests;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;

/**
 * Turns a plugin on or off for when Kijkbuis starts again: {@code { "on": true }}.
 */
public class UpdatePluginHandler extends AuthenticatedHandler {

    private static final Logger LOGGER = LogManager.getLogger(UpdatePluginHandler.class);

    public UpdatePluginHandler(@NotNull KijkbuisApp app) {
        super(app, Privilege.ADMIN);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        JsonObject body = Requests.jsonBody(exchange);
        JsonElement on = body.get("on");
        if (on == null || !on.isJsonPrimitive() || !on.getAsJsonPrimitive().isBoolean()) {
            throw new ApiException(StatusCodes.BAD_REQUEST, "on must be true or false");
        }
        String id = Requests.pathParam(exchange, "plugin");
        if (!this.app.pluginManager().setOn(id, on.getAsBoolean())) {
            throw new ApiException(StatusCodes.NOT_FOUND, "Plugin not found");
        }
        LOGGER.info("{} turned plugin {} {} for when Kijkbuis restarts", user.username(), id, on.getAsBoolean() ? "on" : "off");
        Responses.json(exchange, PluginJson.find(this.app, id));
    }

}
