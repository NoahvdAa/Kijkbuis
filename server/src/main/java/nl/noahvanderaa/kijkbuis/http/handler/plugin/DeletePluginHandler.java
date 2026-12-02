package nl.noahvanderaa.kijkbuis.http.handler.plugin;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.http.Requests;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;

/**
 * Deletes a plugin that doesn't come with Kijkbuis. If it's running, it keeps running until Kijkbuis stops. Its data
 * stays, unless the query has {@code data=true}, which only works when it isn't running.
 */
public class DeletePluginHandler extends AuthenticatedHandler {

    private static final Logger LOGGER = LogManager.getLogger(DeletePluginHandler.class);

    public DeletePluginHandler(@NotNull KijkbuisApp app) {
        super(app, Privilege.ADMIN);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        String id = Requests.pathParam(exchange, "plugin");
        boolean data = "true".equals(Requests.queryParam(exchange, "data"));
        try {
            if (!this.app.pluginManager().delete(id, data)) {
                throw new ApiException(StatusCodes.NOT_FOUND, "Plugin not found");
            }
        } catch (IllegalStateException ex) {
            throw new ApiException(StatusCodes.CONFLICT, ex.getMessage());
        }
        LOGGER.info("{} deleted plugin {}{}", user.username(), id, data ? " and its data" : "");
        exchange.setStatusCode(StatusCodes.NO_CONTENT);
    }

}
