package nl.noahvanderaa.kijkbuis.auth;

import nl.noahvanderaa.kijkbuis.database.Database;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Keeps track of API keys, which let scripts use the API without logging in. Every key belongs to a user and can do what
 * they can, until it's revoked or expires.
 */
public class ApiKeyManager {

    /**
     * What every key starts with, so people (and tools that look for leaked secrets) can tell what it is
     */
    private static final String PREFIX = "kijkbuis_";
    /**
     * How far behind the time a key was last used can be, so a busy script doesn't write to the database every request
     */
    private static final Duration LAST_USED_PRECISION = Duration.ofMinutes(1);
    private static final String SELECT_KEYS = "SELECT id, user_id, name, created_at, last_used_at, expires_at FROM api_keys ";

    private final Database database;

    public ApiKeyManager(@NotNull Database database) {
        this.database = database;
    }

    /**
     * @return whether a token looks like an API key, rather than something meant for a proxy in front of Kijkbuis
     */
    public static boolean isKey(@NotNull String token) {
        return token.startsWith(PREFIX);
    }

    /**
     * @param expiresAt when the key stops working, or null if it doesn't
     * @return the new key, with the token to hand to its owner. It can't be looked up again later.
     */
    @NotNull
    public CreatedApiKey create(@NotNull User owner, @NotNull String name, @Nullable Instant expiresAt) throws SQLException {
        String token = PREFIX + Tokens.generate();
        // The database keeps milliseconds, so the key is the same when it's listed later
        ApiKey key = new ApiKey(UUID.randomUUID(), owner.id(), name, Instant.ofEpochMilli(System.currentTimeMillis()), null,
                expiresAt != null ? Instant.ofEpochMilli(expiresAt.toEpochMilli()) : null);

        try (Connection connection = this.database.connection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO api_keys (id, user_id, name, token_hash, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)"
             )) {
            statement.setString(1, key.id().toString());
            statement.setString(2, owner.id().toString());
            statement.setString(3, name);
            statement.setString(4, Tokens.hash(token));
            statement.setLong(5, key.createdAt().toEpochMilli());
            statement.setObject(6, key.expiresAt() != null ? key.expiresAt().toEpochMilli() : null);
            statement.executeUpdate();
        }
        return new CreatedApiKey(key, token);
    }

    /**
     * Looks up the key a token belongs to, and keeps track of when it was used.
     *
     * @return the key, or null if the token is unknown, revoked or expired
     */
    @Nullable
    public ApiKey resolve(@NotNull String token) throws SQLException {
        long now = System.currentTimeMillis();
        try (Connection connection = this.database.connection()) {
            ApiKey key;
            try (PreparedStatement statement = connection.prepareStatement(SELECT_KEYS + "WHERE token_hash = ? AND (expires_at IS NULL OR expires_at > ?)")) {
                statement.setString(1, Tokens.hash(token));
                statement.setLong(2, now);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) {
                        return null;
                    }
                    key = readKey(resultSet);
                }
            }
            if (key.lastUsedAt() == null || key.lastUsedAt().toEpochMilli() <= now - LAST_USED_PRECISION.toMillis()) {
                try (PreparedStatement statement = connection.prepareStatement("UPDATE api_keys SET last_used_at = ? WHERE id = ?")) {
                    statement.setLong(1, now);
                    statement.setString(2, key.id().toString());
                    statement.executeUpdate();
                }
            }
            return key;
        }
    }

    /**
     * @param userId only list this user's keys, or null for everyone's
     * @return the keys, the newest first. Expired ones are included, so their owner can see why a script stopped working.
     */
    @NotNull
    public List<ApiKey> list(@Nullable UUID userId) throws SQLException {
        try (Connection connection = this.database.connection();
             PreparedStatement statement = connection.prepareStatement(SELECT_KEYS + (userId != null ? "WHERE user_id = ? " : "") + "ORDER BY created_at DESC, id")) {
            if (userId != null) {
                statement.setString(1, userId.toString());
            }
            List<ApiKey> keys = new ArrayList<>();
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    keys.add(readKey(resultSet));
                }
            }
            return keys;
        }
    }

    /**
     * Revokes a key, which stops working right away.
     *
     * @param userId the user the key must belong to, or null if it can be anyone's
     * @return whether there was such a key
     */
    public boolean revoke(@NotNull UUID id, @Nullable UUID userId) throws SQLException {
        try (Connection connection = this.database.connection();
             PreparedStatement statement = connection.prepareStatement("DELETE FROM api_keys WHERE id = ?" + (userId != null ? " AND user_id = ?" : ""))) {
            statement.setString(1, id.toString());
            if (userId != null) {
                statement.setString(2, userId.toString());
            }
            return statement.executeUpdate() > 0;
        }
    }

    /**
     * Revokes all of a user's keys.
     *
     * @return the number of keys that were revoked
     */
    public int revokeAllOf(@NotNull UUID userId) throws SQLException {
        try (Connection connection = this.database.connection();
             PreparedStatement statement = connection.prepareStatement("DELETE FROM api_keys WHERE user_id = ?")) {
            statement.setString(1, userId.toString());
            return statement.executeUpdate();
        }
    }

    @NotNull
    private static ApiKey readKey(@NotNull ResultSet resultSet) throws SQLException {
        return new ApiKey(UUID.fromString(resultSet.getString("id")), UUID.fromString(resultSet.getString("user_id")), resultSet.getString("name"),
                Instant.ofEpochMilli(resultSet.getLong("created_at")), readInstant(resultSet, "last_used_at"), readInstant(resultSet, "expires_at"));
    }

    @Nullable
    private static Instant readInstant(@NotNull ResultSet resultSet, @NotNull String column) throws SQLException {
        long millis = resultSet.getLong(column);
        return resultSet.wasNull() ? null : Instant.ofEpochMilli(millis);
    }

    /**
     * @param token what to send along with requests, which isn't stored anywhere
     */
    public record CreatedApiKey(@NotNull ApiKey key, @NotNull String token) {
    }

}
