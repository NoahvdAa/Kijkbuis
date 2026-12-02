package nl.noahvanderaa.kijkbuis.http.handler.plugin;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.plugin.PluginInfo;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.plugin.PluginManager;
import nl.noahvanderaa.kijkbuis.plugin.UiRegistry;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.sql.SQLException;

/**
 * Turns plugins into JSON for admins.
 */
final class PluginJson {

    private PluginJson() {
    }

    /**
     * @return the plugin with the ID as admins see it
     * @throws ApiException if there's no such plugin
     */
    @NotNull
    static JsonObject find(@NotNull KijkbuisApp app, @NotNull String id) throws IOException, SQLException {
        for (PluginManager.PluginStatus plugin : app.pluginManager().overview()) {
            if (id.equals(plugin.id())) {
                return serialize(app, plugin);
            }
        }
        throw new ApiException(StatusCodes.NOT_FOUND, "Plugin not found");
    }

    @NotNull
    static JsonObject serialize(@NotNull KijkbuisApp app, @NotNull PluginManager.PluginStatus plugin) {
        PluginInfo info = plugin.info();
        JsonObject obj = new JsonObject();
        obj.addProperty("id", plugin.id());
        obj.addProperty("file", plugin.file());
        obj.addProperty("name", info != null ? info.name() : plugin.file());
        obj.addProperty("version", info != null ? info.version() : null);
        obj.addProperty("description", info != null ? info.description() : null);
        obj.addProperty("apiVersion", info != null ? info.apiVersion() : null);
        // The version changes with the icon, so browsers can keep it for good
        obj.addProperty("iconUrl", plugin.icon() != null && plugin.id() != null ? "/api/plugins/" + plugin.id() + "/icon?v=" + plugin.icon().version() : null);
        obj.addProperty("builtIn", plugin.builtIn());
        obj.addProperty("running", plugin.running());
        obj.addProperty("on", plugin.on());
        obj.addProperty("removed", plugin.removed());
        obj.addProperty("problem", plugin.problem());
        // Only running plugins have pages
        JsonArray pages = new JsonArray();
        if (plugin.running()) {
            for (UiRegistry.RegisteredPage page : app.uiRegistry().pages(UiRegistry.Area.ADMIN, plugin.id(), null)) {
                JsonObject item = page(page);
                JsonArray subPages = new JsonArray();
                for (UiRegistry.RegisteredPage subPage : app.uiRegistry().pages(UiRegistry.Area.ADMIN, plugin.id(), page.id())) {
                    subPages.add(page(subPage));
                }
                item.add("subPages", subPages);
                pages.add(item);
            }
        }
        obj.add("pages", pages);
        return obj;
    }

    @NotNull
    private static JsonObject page(@NotNull UiRegistry.RegisteredPage page) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", page.id());
        obj.addProperty("title", page.title());
        return obj;
    }

}
