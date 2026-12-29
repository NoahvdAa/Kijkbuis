package nl.noahvanderaa.kijkbuis.plugin;

import nl.noahvanderaa.kijkbuis.api.http.RequestHandler;
import nl.noahvanderaa.kijkbuis.api.plugin.PluginInfo;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RouteRegistryTest {

    private static final PluginInfo PLUGIN = new PluginInfo("plugin", "Plugin", "1.0.0", "Plugin", "0.0", null, null);
    private static final PluginInfo OTHER_PLUGIN = new PluginInfo("other", "Other plugin", "1.0.0", "Other", "0.0", null, null);
    private static final RequestHandler HANDLER = (user, request) -> null;

    private final RouteRegistry registry = new RouteRegistry();

    @Test
    void routesBelongToTheirPlugin() {
        this.registry.register(PLUGIN, "history", HANDLER);
        this.registry.register(OTHER_PLUGIN, "history", HANDLER);
        assertNotNull(this.registry.route("plugin", "history"));
        assertNull(this.registry.route("plugin", "other"));
        assertThrows(IllegalArgumentException.class, () -> this.registry.register(PLUGIN, "history", HANDLER), "One handler per path");

        this.registry.unregisterAll(PLUGIN);
        assertNull(this.registry.route("plugin", "history"));
        assertNotNull(this.registry.route("other", "history"));
    }

    @Test
    void rejectsPathsThatCantWork() {
        for (String path : List.of("", "/history", "history/", "../history", "History")) {
            assertThrows(IllegalArgumentException.class, () -> this.registry.register(PLUGIN, path, HANDLER), path);
        }
        this.registry.register(PLUGIN, "history/per-channel", HANDLER);
    }

}
