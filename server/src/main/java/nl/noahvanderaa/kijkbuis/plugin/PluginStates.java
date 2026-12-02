package nl.noahvanderaa.kijkbuis.plugin;

import nl.noahvanderaa.kijkbuis.database.Database;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

/**
 * Which plugins admins turned on or off, which takes effect the next time Kijkbuis starts. Plugins nobody chose for
 * are on if they're built in, and off otherwise, see {@link PluginManager}.
 */
public class PluginStates {

    private final Database database;

    public PluginStates(@NotNull Database database) {
        this.database = database;
    }

    /**
     * @return whether each plugin admins chose for is on, by plugin ID
     */
    @NotNull
    public Map<String, Boolean> all() throws SQLException {
        Map<String, Boolean> states = new HashMap<>();
        try (Connection connection = this.database.connection();
             PreparedStatement statement = connection.prepareStatement("SELECT plugin_id, enabled FROM plugin_states");
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                states.put(result.getString("plugin_id"), result.getBoolean("enabled"));
            }
        }
        return states;
    }

    public void set(@NotNull String pluginId, boolean enabled) throws SQLException {
        try (Connection connection = this.database.connection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO plugin_states (plugin_id, enabled) VALUES (?, ?) ON CONFLICT (plugin_id) DO UPDATE SET enabled = excluded.enabled")) {
            statement.setString(1, pluginId);
            statement.setBoolean(2, enabled);
            statement.executeUpdate();
        }
    }

    /**
     * Forgets what admins chose for a plugin, such as when it's deleted, so it's back to its default.
     */
    public void forget(@NotNull String pluginId) throws SQLException {
        try (Connection connection = this.database.connection();
             PreparedStatement statement = connection.prepareStatement("DELETE FROM plugin_states WHERE plugin_id = ?")) {
            statement.setString(1, pluginId);
            statement.executeUpdate();
        }
    }

}
