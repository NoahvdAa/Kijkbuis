package nl.noahvanderaa.kijkbuis.plugin;

import nl.noahvanderaa.kijkbuis.api.http.RequestHandler;
import nl.noahvanderaa.kijkbuis.api.plugin.PluginInfo;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The routes plugins add to the API, for scripts and other services.
 */
public class RouteRegistry {

    private static final Pattern PATH = Pattern.compile("[a-z0-9][a-z0-9-]*(?:/[a-z0-9][a-z0-9-]*)*");

    private final Map<RouteKey, RegisteredRoute> routes = new ConcurrentHashMap<>();

    /**
     * @throws IllegalArgumentException if the path isn't valid, or the plugin already handles it
     */
    public void register(@NotNull PluginInfo plugin, @NotNull String path, @NotNull RequestHandler handler) {
        if (!PATH.matcher(path).matches()) {
            throw new IllegalArgumentException("A route's path must be lowercase letters, digits and dashes, with slashes in between, rather than " + path);
        }
        if (this.routes.putIfAbsent(new RouteKey(plugin.id(), path), new RegisteredRoute(plugin, handler)) != null) {
            throw new IllegalArgumentException(plugin.name() + " already handles requests to " + path);
        }
    }

    /**
     * Removes every route of a plugin, such as when it's disabled.
     */
    public void unregisterAll(@NotNull PluginInfo plugin) {
        this.routes.keySet().removeIf((key) -> key.pluginId().equals(plugin.id()));
    }

    /**
     * @return what handles requests to the path, or null if nothing does
     */
    @Nullable
    public RegisteredRoute route(@NotNull String pluginId, @NotNull String path) {
        return this.routes.get(new RouteKey(pluginId, path));
    }

    /**
     * @param plugin the plugin that handles the requests
     */
    public record RegisteredRoute(@NotNull PluginInfo plugin, @NotNull RequestHandler handler) {
    }

    private record RouteKey(@NotNull String pluginId, @NotNull String path) {
    }

}
