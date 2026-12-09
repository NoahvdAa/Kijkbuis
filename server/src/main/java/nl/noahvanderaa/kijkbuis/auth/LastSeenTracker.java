package nl.noahvanderaa.kijkbuis.auth;

import nl.noahvanderaa.kijkbuis.database.Database;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps track of when sessions were last used, and so when their users were last seen. Nearly every request uses a
 * session, so this is kept in memory and written to the database in one go every now and then.
 */
public class LastSeenTracker {

    private final Database database;
    /**
     * When sessions were used since the last {@link #flush()}, by session ID.
     */
    private final Map<String, Seen> unsaved = new ConcurrentHashMap<>();

    public LastSeenTracker(@NotNull Database database) {
        this.database = database;
    }

    /**
     * Notes that a session is in use right now, which means its user is too. This doesn't touch the database, see
     * {@link #flush()}.
     *
     * @param sessionId the session, see {@link SessionManager#idOf}
     * @param userId    the user the session belongs to
     */
    public void markSeen(@NotNull String sessionId, @NotNull UUID userId) {
        this.unsaved.put(sessionId, new Seen(userId, System.currentTimeMillis()));
    }

    /**
     * @return when the session was used since the last flush, in epoch milliseconds, or 0 if it wasn't
     */
    public long unsavedSessionSeenAt(@NotNull String sessionId) {
        Seen seen = this.unsaved.get(sessionId);
        return seen != null ? seen.at() : 0L;
    }

    /**
     * @return when users were seen since the last flush, in epoch milliseconds, of those that were
     */
    @NotNull
    public Map<UUID, Long> unsavedUsersSeenAt() {
        return usersSeenAt(this.unsaved);
    }

    /**
     * Writes when sessions and their users were last seen to the database, in one transaction. Users are updated even
     * if their session ended in the meantime, such as when they logged out.
     */
    public void flush() throws SQLException {
        if (this.unsaved.isEmpty()) {
            return;
        }

        Map<String, Seen> flushing = new HashMap<>(this.unsaved);
        try (Connection connection = this.database.connection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement sessions = connection.prepareStatement("UPDATE sessions SET last_seen_at = MAX(last_seen_at, ?) WHERE token_hash = ?");
                 PreparedStatement users = connection.prepareStatement("UPDATE users SET last_seen_at = MAX(last_seen_at, ?) WHERE id = ?")) {
                for (Map.Entry<String, Seen> entry : flushing.entrySet()) {
                    sessions.setLong(1, entry.getValue().at());
                    sessions.setString(2, entry.getKey());
                    sessions.addBatch();
                }
                sessions.executeBatch();

                for (Map.Entry<UUID, Long> entry : usersSeenAt(flushing).entrySet()) {
                    users.setLong(1, entry.getValue());
                    users.setString(2, entry.getKey().toString());
                    users.addBatch();
                }
                users.executeBatch();

                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            }
        }
        // Only forgets the sessions that weren't used again in the meantime
        flushing.forEach(this.unsaved::remove);
    }

    /**
     * @return when each user was last seen, which is when the most recently used of their sessions was
     */
    @NotNull
    private static Map<UUID, Long> usersSeenAt(@NotNull Map<String, Seen> sessions) {
        Map<UUID, Long> users = new HashMap<>();
        for (Seen seen : sessions.values()) {
            users.merge(seen.userId(), seen.at(), Math::max);
        }
        return users;
    }

    private record Seen(@NotNull UUID userId, long at) {
    }

}
