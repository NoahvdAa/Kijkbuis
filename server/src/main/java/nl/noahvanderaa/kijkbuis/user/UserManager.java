package nl.noahvanderaa.kijkbuis.user;

import nl.noahvanderaa.kijkbuis.api.user.Users;
import nl.noahvanderaa.kijkbuis.auth.OidcIdentity;
import nl.noahvanderaa.kijkbuis.config.KijkbuisConfig;
import nl.noahvanderaa.kijkbuis.database.Database;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class UserManager implements Users {

    private final Database database;
    private final KijkbuisConfig.AuthConfig authConfig;
    /**
     * When users were seen since the last {@link #flushLastSeen()}. Nearly every request marks its user as seen, so
     * this is kept in memory and written to the database in one go every now and then.
     */
    private final Map<UUID, Long> unsavedLastSeen = new ConcurrentHashMap<>();

    public UserManager(@NotNull Database database, @NotNull KijkbuisConfig.AuthConfig authConfig) {
        this.database = database;
        this.authConfig = authConfig;
    }

    /**
     * Creates or updates the user belonging to an SSO identity.
     * The user's profile and groups are replaced with the ones reported by the identity provider.
     *
     * @param identity the identity reported by the identity provider
     * @return the up-to-date user
     */
    @NotNull
    public User upsert(@NotNull OidcIdentity identity) throws SQLException {
        long now = System.currentTimeMillis();
        try (Connection connection = this.database.connection()) {
            connection.setAutoCommit(false);
            try {
                UUID id;
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO users (id, oidc_issuer, oidc_subject, username, display_name, created_at, last_seen_at) VALUES (?, ?, ?, ?, ?, ?, ?) " +
                                "ON CONFLICT (oidc_issuer, oidc_subject) DO UPDATE SET username = excluded.username, display_name = excluded.display_name, last_seen_at = excluded.last_seen_at " +
                                "RETURNING id"
                )) {
                    statement.setString(1, UUID.randomUUID().toString());
                    statement.setString(2, identity.issuer());
                    statement.setString(3, identity.subject());
                    statement.setString(4, identity.username());
                    statement.setString(5, identity.displayName());
                    statement.setLong(6, now);
                    statement.setLong(7, now);
                    try (ResultSet resultSet = statement.executeQuery()) {
                        resultSet.next();
                        id = UUID.fromString(resultSet.getString("id"));
                    }
                }

                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM user_groups WHERE user_id = ?")) {
                    statement.setString(1, id.toString());
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement("INSERT INTO user_groups (user_id, group_name) VALUES (?, ?)")) {
                    for (String group : identity.groups()) {
                        statement.setString(1, id.toString());
                        statement.setString(2, group);
                        statement.addBatch();
                    }
                    statement.executeBatch();
                }

                connection.commit();
                return this.user(id, identity.username(), identity.displayName(), identity.groups());
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    /**
     * Notes that a user is active right now. This doesn't touch the database, see {@link #flushLastSeen()}.
     */
    public void markSeen(@NotNull UUID id) {
        this.unsavedLastSeen.put(id, System.currentTimeMillis());
    }

    /**
     * Writes when users were last seen to the database, in one transaction.
     */
    public void flushLastSeen() throws SQLException {
        if (this.unsavedLastSeen.isEmpty()) {
            return;
        }

        Map<UUID, Long> flushing = new HashMap<>(this.unsavedLastSeen);
        try (Connection connection = this.database.connection();
             PreparedStatement statement = connection.prepareStatement("UPDATE users SET last_seen_at = MAX(last_seen_at, ?) WHERE id = ?")) {
            connection.setAutoCommit(false);
            try {
                for (Map.Entry<UUID, Long> entry : flushing.entrySet()) {
                    statement.setLong(1, entry.getValue());
                    statement.setString(2, entry.getKey().toString());
                    statement.addBatch();
                }
                statement.executeBatch();
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            }
        }
        // Only forgets the users that weren't seen again in the meantime
        flushing.forEach(this.unsavedLastSeen::remove);
    }

    /**
     * @return every user that ever logged in, the most recently seen first
     */
    @NotNull
    public List<UserDetails> list() throws SQLException {
        try (Connection connection = this.database.connection()) {
            Map<UUID, Set<String>> groups = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement("SELECT user_id, group_name FROM user_groups");
                 ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    groups.computeIfAbsent(UUID.fromString(resultSet.getString("user_id")), (id) -> new HashSet<>()).add(resultSet.getString("group_name"));
                }
            }

            List<UserDetails> users = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT u.id, u.username, u.display_name, u.created_at, u.last_seen_at, " +
                            "(SELECT COUNT(*) FROM sessions s WHERE s.user_id = u.id AND s.expires_at > ?) AS session_count " +
                            "FROM users u"
            )) {
                statement.setLong(1, System.currentTimeMillis());
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        UUID id = UUID.fromString(resultSet.getString("id"));
                        User user = this.user(id, resultSet.getString("username"), resultSet.getString("display_name"), groups.getOrDefault(id, Set.of()));
                        // The database can be a minute behind
                        long lastSeenAt = Math.max(resultSet.getLong("last_seen_at"), this.unsavedLastSeen.getOrDefault(id, 0L));
                        users.add(new UserDetails(user, Instant.ofEpochMilli(resultSet.getLong("created_at")),
                                Instant.ofEpochMilli(lastSeenAt), resultSet.getInt("session_count")));
                    }
                }
            }
            users.sort(Comparator.comparing(UserDetails::lastSeenAt).reversed());
            return users;
        }
    }

    @Override
    @Nullable
    public User find(@NotNull UUID id) {
        try (Connection connection = this.database.connection()) {
            String username;
            String displayName;
            try (PreparedStatement statement = connection.prepareStatement("SELECT username, display_name FROM users WHERE id = ?")) {
                statement.setString(1, id.toString());
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) {
                        return null;
                    }
                    username = resultSet.getString("username");
                    displayName = resultSet.getString("display_name");
                }
            }

            Set<String> groups = new HashSet<>();
            try (PreparedStatement statement = connection.prepareStatement("SELECT group_name FROM user_groups WHERE user_id = ?")) {
                statement.setString(1, id.toString());
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        groups.add(resultSet.getString("group_name"));
                    }
                }
            }
            return this.user(id, username, displayName, groups);
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to read user " + id, ex);
        }
    }

    @Override
    @NotNull
    public List<nl.noahvanderaa.kijkbuis.api.user.User> all() {
        try {
            return List.copyOf(this.list().stream()
                    .map(UserDetails::user)
                    .sorted(Comparator.comparing(User::displayName, String.CASE_INSENSITIVE_ORDER).thenComparing(User::username))
                    .toList());
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to read the users", ex);
        }
    }

    /**
     * Creates a user object, granting the privileges their groups give them.
     */
    @NotNull
    public User user(@NotNull UUID id, @NotNull String username, @NotNull String displayName, @NotNull Collection<String> groups) {
        return new User(id, username, displayName, Set.copyOf(groups), this.authConfig.privilegesFor(groups));
    }

}
