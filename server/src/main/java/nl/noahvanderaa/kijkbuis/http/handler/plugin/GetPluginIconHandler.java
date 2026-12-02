package nl.noahvanderaa.kijkbuis.http.handler.plugin;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.http.Requests;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.plugin.LoadedPlugin;
import nl.noahvanderaa.kijkbuis.plugin.PluginManager;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;

/**
 * Serves the icon of a running plugin from its jar, or for admins, the icon of any plugin Kijkbuis found.
 */
public class GetPluginIconHandler extends AuthenticatedHandler {

    public GetPluginIconHandler(@NotNull KijkbuisApp app) {
        super(app);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        String id = Requests.pathParam(exchange, "plugin");
        LoadedPlugin.Icon icon = null;
        LoadedPlugin running = this.app.pluginManager().find(id);
        if (running != null) {
            icon = running.icon();
        } else if (user.hasPrivilege(Privilege.ADMIN)) {
            // Only admins see the plugins that aren't running
            for (PluginManager.PluginStatus plugin : this.app.pluginManager().overview()) {
                if (id.equals(plugin.id())) {
                    icon = plugin.icon();
                }
            }
        }
        if (icon == null) {
            throw new ApiException(StatusCodes.NOT_FOUND, "Not found");
        }
        Responses.image(exchange, icon.contentType(), icon.data());
    }

}
