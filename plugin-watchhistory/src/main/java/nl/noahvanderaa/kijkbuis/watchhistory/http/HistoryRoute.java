package nl.noahvanderaa.kijkbuis.watchhistory.http;

import nl.noahvanderaa.kijkbuis.api.http.Request;
import nl.noahvanderaa.kijkbuis.api.http.RequestException;
import nl.noahvanderaa.kijkbuis.api.http.RequestHandler;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.api.user.User;
import nl.noahvanderaa.kijkbuis.watchhistory.WatchHistoryPlugin;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Gives admins' scripts and services everything that was watched between two times. Sessions that are only partly in between are
 * included as a whole, so those still have to be cut off.
 * <p>
 * The query has the times as from and to, in milliseconds since the epoch, and optionally the username of who to get
 * the history of. Without one, it's everyone's.
 */
public class HistoryRoute implements RequestHandler {

    private final WatchHistoryPlugin plugin;

    public HistoryRoute(@NotNull WatchHistoryPlugin plugin) {
        this.plugin = plugin;
    }

    @NotNull
    @Override
    public Object handle(@NotNull User user, @NotNull Request request) throws SQLException {
        if (!user.hasPrivilege(Privilege.ADMIN)) {
            throw new RequestException(403, "Only admins can see the watch history");
        }

        long from = timestamp(request, "from");
        long to = timestamp(request, "to");
        if (from >= to) {
            throw new RequestException(400, "from must be before to");
        }

        String username = request.query("username");
        // Usernames aren't unique: someone gets a new user when their account at the identity provider is replaced. So
        // this can find several, which are all theirs.
        Map<String, String> usernames = this.plugin.context().users().all().stream()
                .filter((someone) -> username == null || someone.username().equalsIgnoreCase(username))
                .collect(Collectors.toMap((someone) -> someone.id().toString(), User::username));
        if (username != null && usernames.isEmpty()) {
            throw new RequestException(404, "There's no user with this username");
        }

        return Map.of("sessions", this.sessions(from, to, usernames));
    }

    /**
     * @param usernames the usernames of the users to get the sessions of, by their IDs
     */
    @NotNull
    private List<Map<String, Object>> sessions(long from, long to, @NotNull Map<String, String> usernames) throws SQLException {
        Map<String, Map<String, Object>> sessions = new LinkedHashMap<>();
        try (
                Connection connection = this.plugin.context().database().getConnection();
                PreparedStatement ps = connection.prepareStatement(
                        "SELECT s.id, s.user_id, s.channel_id, s.channel_name, s.started_at, s.ended_at, " +
                                "p.name AS programme_name, p.started_at AS programme_started_at, p.ended_at AS programme_ended_at " +
                                "FROM playback_sessions s LEFT JOIN playback_session_programmes p ON p.playback_session_id = s.id " +
                                "WHERE s.started_at < ? AND s.ended_at > ? ORDER BY s.started_at, s.id, p.started_at"
                )
        ) {
            ps.setLong(1, to);
            ps.setLong(2, from);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String username = usernames.get(rs.getString("user_id"));
                    if (username == null) {
                        continue;
                    }

                    String id = rs.getString("id");
                    Map<String, Object> session = sessions.get(id);
                    if (session == null) {
                        session = new LinkedHashMap<>();
                        session.put("username", username);
                        session.put("channelId", rs.getString("channel_id"));
                        session.put("channelName", rs.getString("channel_name"));
                        session.put("startedAt", rs.getLong("started_at"));
                        session.put("endedAt", rs.getLong("ended_at"));
                        session.put("programmes", new ArrayList<Map<String, Object>>());
                        sessions.put(id, session);
                    }

                    String programmeName = rs.getString("programme_name");
                    if (programmeName != null) {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> programmes = (List<Map<String, Object>>) session.get("programmes");
                        programmes.add(Map.of(
                                "name", programmeName,
                                "startedAt", rs.getLong("programme_started_at"),
                                "endedAt", rs.getLong("programme_ended_at")
                        ));
                    }
                }
            }
        }
        return List.copyOf(sessions.values());
    }

    private static long timestamp(@NotNull Request request, @NotNull String name) {
        String value = request.query(name);
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw new RequestException(400, name + " must be a time in milliseconds since the epoch");
        }
    }

}
