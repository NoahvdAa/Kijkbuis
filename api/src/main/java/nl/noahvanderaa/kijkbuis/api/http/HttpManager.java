package nl.noahvanderaa.kijkbuis.api.http;

import org.jetbrains.annotations.NotNull;

/**
 * Where a plugin adds routes to Kijkbuis' API, for scripts and other services to get data from. They stay until the plugin is
 * disabled.
 */
public interface HttpManager {

    /**
     * Handles GET requests to {@code /api/plugins/<plugin id>/routes/<path>}. Everyone who can log
     * in can make them, with their session or an API key, so the handler has to check whether they may see what it
     * responds with.
     *
     * @param path the path of the route within the plugin, such as history: lowercase letters, digits and dashes, with
     *             slashes in between
     * @throws IllegalArgumentException if the path isn't valid, or the plugin already handles it
     */
    void get(@NotNull String path, @NotNull RequestHandler handler);

}
