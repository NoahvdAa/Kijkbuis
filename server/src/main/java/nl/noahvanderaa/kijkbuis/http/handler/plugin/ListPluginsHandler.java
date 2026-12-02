package nl.noahvanderaa.kijkbuis.http.handler.plugin;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.undertow.server.HttpServerExchange;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.plugin.PluginManager;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;

/**
 * Lists every plugin Kijkbuis found and every one that's running: the built-in ones first, then the others, and last
 * the ones that were deleted while they're running. With the pages the running ones add to the admin screens.
 */
public class ListPluginsHandler extends AuthenticatedHandler {

    public ListPluginsHandler(@NotNull KijkbuisApp app) {
        super(app, Privilege.ADMIN);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        JsonArray plugins = new JsonArray();
        for (PluginManager.PluginStatus plugin : this.app.pluginManager().overview()) {
            plugins.add(PluginJson.serialize(this.app, plugin));
        }
        JsonObject obj = new JsonObject();
        obj.add("plugins", plugins);
        obj.addProperty("uploadsAllowed", this.app.config().plugins().allowUploads());
        obj.addProperty("safeMode", this.app.pluginManager().safeMode());
        Responses.json(exchange, obj);
    }

}
