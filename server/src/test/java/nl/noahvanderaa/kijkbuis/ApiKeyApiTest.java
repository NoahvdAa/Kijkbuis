package nl.noahvanderaa.kijkbuis;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static nl.noahvanderaa.kijkbuis.TestServer.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiKeyApiTest {

    @TempDir
    static Path tempDir;
    private static MockPlaylistServer upstream;
    private static TestServer server;
    private static String admin;
    private static String playlistId;

    @BeforeAll
    static void startServers() throws Exception {
        upstream = new MockPlaylistServer();
        upstream.serve("/channels.m3u", 200, """
                #EXTM3U
                #EXTINF:-1,Channel
                http://upstream.example/channel.ts
                """);
        server = TestServer.start(tempDir);
        admin = server.login("keys-admin", "admin", List.of("admins"));

        JsonObject body = new JsonObject();
        body.addProperty("name", "Playlist");
        body.addProperty("url", upstream.url("/channels.m3u"));
        HttpResponse<String> response = server.send("POST", "/api/playlists", admin, body.toString());
        assertEquals(201, response.statusCode(), response.body());
        playlistId = json(response).getAsJsonObject().get("id").getAsString();
    }

    @AfterAll
    static void stopServers() {
        if (server != null) {
            server.close();
        }
        if (upstream != null) {
            upstream.close();
        }
    }

    @Test
    void refreshesAPlaylistWithoutLoggingIn() throws Exception {
        JsonObject key = create(admin, "Cron job", null);
        assertTrue(key.get("token").getAsString().startsWith("kijkbuis_"));
        assertTrue(key.get("lastUsedAt").isJsonNull());

        HttpResponse<String> response = refresh(token(key));
        assertEquals(200, response.statusCode(), response.body());
        JsonObject result = json(response).getAsJsonObject();
        assertEquals(1, result.get("channelCount").getAsInt());
        assertTrue(result.get("lastRefreshError").isJsonNull());

        assertFalse(listed(admin, id(key)).get("lastUsedAt").isJsonNull());
    }

    @Test
    void keysAreOnlyShownOnceAndStoredHashed() throws Exception {
        JsonObject key = create(admin, "Only once", null);
        assertFalse(server.get("/api/me/api-keys", admin).body().contains(token(key)));
        assertFalse(server.get("/api/api-keys", admin).body().contains(token(key)));

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + tempDir.resolve("kijkbuis.db"));
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT token_hash FROM api_keys")) {
            while (resultSet.next()) {
                assertEquals(64, resultSet.getString(1).length());
                assertFalse(token(key).contains(resultSet.getString(1)));
            }
        }
    }

    @Test
    void keysCanDoWhatTheirOwnerCan() throws Exception {
        String token = token(create(admin, "Everything", null));
        for (String path : List.of("/api/me", "/api/me/sessions", "/api/me/api-keys", "/api/api-keys", "/api/playlists", "/api/playlists/" + playlistId, "/api/channels", "/api/users", "/api/plugins")) {
            assertEquals(200, withKey("GET", path, token, null, null).statusCode(), path);
        }
        assertEquals("admin", json(withKey("GET", "/api/me", token, null, null)).getAsJsonObject().get("username").getAsString());
        assertEquals(201, withKey("POST", "/api/me/api-keys", token, null, body("Made by a key", null).toString()).statusCode());

        String viewer = server.login("keys-viewer", "viewer", List.of());
        String viewerToken = token(create(viewer, "Not an admin", null));
        assertEquals(200, withKey("GET", "/api/channels", viewerToken, null, null).statusCode());
        assertEquals(403, withKey("GET", "/api/users", viewerToken, null, null).statusCode());
        assertEquals(403, refresh(viewerToken).statusCode());
        assertEquals("viewer", json(withKey("GET", "/api/me", viewerToken, admin, null)).getAsJsonObject().get("username").getAsString(), "A key counts, even next to a session");
    }

    @Test
    void keysCannotDoMoreThanTheirOwner() throws Exception {
        String formerAdmin = server.login("keys-former", "former", List.of("admins"));
        String token = token(create(formerAdmin, "From before", null));
        assertEquals(200, refresh(token).statusCode());
        server.login("keys-former", "former", List.of());
        assertEquals(403, refresh(token).statusCode(), "Their key loses what they lose");
    }

    @Test
    void keysAreNotSessions() throws Exception {
        String owner = server.login("keys-sessions", "sessions", List.of());
        String token = token(create(owner, "Signs out browsers", null));
        JsonArray sessions = json(withKey("GET", "/api/me/sessions", token, null, null)).getAsJsonArray();
        assertEquals(1, sessions.size());
        assertFalse(sessions.get(0).getAsJsonObject().get("current").getAsBoolean());

        assertEquals(204, withKey("DELETE", "/api/me/sessions", token, null, null).statusCode());
        assertEquals(401, server.get("/api/me", owner).statusCode());
        assertEquals(200, withKey("GET", "/api/me", token, null, null).statusCode());
    }

    @Test
    void revokedKeysStopWorking() throws Exception {
        String other = server.login("keys-other", "other", List.of("admins"));
        JsonObject key = create(admin, "Revoked", null);
        assertEquals(404, server.send("DELETE", "/api/me/api-keys/" + id(key), other, null).statusCode(), "Only their own there, even for admins");
        assertEquals(200, refresh(token(key)).statusCode());
        assertEquals(204, server.send("DELETE", "/api/me/api-keys/" + id(key), admin, null).statusCode());
        assertEquals(401, refresh(token(key)).statusCode());
        assertEquals(404, server.send("DELETE", "/api/me/api-keys/" + id(key), admin, null).statusCode());

        JsonObject another = create(admin, "Revoked by another admin", null);
        String viewer = server.login("keys-viewer", "viewer", List.of());
        assertEquals(403, server.send("DELETE", "/api/api-keys/" + id(another), viewer, null).statusCode());
        assertEquals(204, server.send("DELETE", "/api/api-keys/" + id(another), other, null).statusCode());
        assertEquals(401, refresh(token(another)).statusCode());
    }

    @Test
    void expiredKeysStopWorkingButStayListed() throws Exception {
        Instant expiresAt = Instant.now().plusMillis(1500L);
        JsonObject key = create(admin, "Short-lived", expiresAt);
        assertEquals(200, refresh(token(key)).statusCode());
        while (!Instant.now().isAfter(expiresAt)) {
            Thread.sleep(50L);
        }
        assertEquals(401, refresh(token(key)).statusCode());
        assertEquals(expiresAt.toEpochMilli(), Instant.parse(listed(admin, id(key)).get("expiresAt").getAsString()).toEpochMilli());
    }

    @Test
    void adminsSeeEveryonesKeysAndSigningSomeoneOutRevokesTheirs() throws Exception {
        String leaving = server.login("keys-leaving", "leaving", List.of("admins"));
        String userId = json(server.get("/api/me", leaving)).getAsJsonObject().get("id").getAsString();
        JsonObject key = create(leaving, "Left behind", null);

        assertEquals(403, server.get("/api/api-keys", server.login("keys-viewer", "viewer", List.of())).statusCode());
        assertEquals(userId, find(json(server.get("/api/api-keys", admin)).getAsJsonArray(), id(key)).get("userId").getAsString());
        assertEquals(0, json(server.get("/api/me/api-keys", admin)).getAsJsonArray().asList().stream()
                .filter((listed) -> listed.getAsJsonObject().get("id").getAsString().equals(id(key))).count(), "It isn't theirs");
        assertEquals(1, find(json(server.get("/api/users", admin)).getAsJsonArray(), userId).get("apiKeyCount").getAsInt());

        // They're signed out already, but their key still works
        assertEquals(204, server.send("POST", "/api/auth/logout", leaving, null).statusCode());
        assertEquals(200, refresh(token(key)).statusCode());
        assertEquals(204, server.send("DELETE", "/api/users/" + userId + "/sessions", admin, null).statusCode());
        assertEquals(401, refresh(token(key)).statusCode());
        assertEquals(0, find(json(server.get("/api/users", admin)).getAsJsonArray(), userId).get("apiKeyCount").getAsInt());
    }

    @Test
    void usingAKeyDoesNotCountAsSeeingItsOwner() throws Exception {
        String owner = server.login("keys-away", "away", List.of("admins"));
        String userId = json(server.get("/api/me", owner)).getAsJsonObject().get("id").getAsString();
        String token = token(create(owner, "While away", null));
        String seenAt = find(json(server.get("/api/users", admin)).getAsJsonArray(), userId).get("lastSeenAt").getAsString();
        Thread.sleep(10L);
        assertEquals(200, refresh(token).statusCode());
        assertEquals(seenAt, find(json(server.get("/api/users", admin)).getAsJsonArray(), userId).get("lastSeenAt").getAsString());
    }

    @Test
    void leavesOtherAuthorizationHeadersAlone() throws Exception {
        // A proxy in front of Kijkbuis can send its own along
        for (String authorization : List.of("Basic dXNlcjpwYXNz", "Bearer some.other.token")) {
            assertEquals(200, server.send("GET", "/api/me", admin, null, Map.of("Authorization", authorization)).statusCode(), authorization);
            assertEquals(401, server.send("GET", "/api/me", null, null, Map.of("Authorization", authorization)).statusCode(), authorization);
        }
        assertEquals(401, refresh("kijkbuis_made-up").statusCode());
    }

    @Test
    void rejectsInvalidKeys() throws Exception {
        for (String body : List.of(
                "{}",
                "{\"name\": \" \"}",
                "{\"name\": \"" + "x".repeat(101) + "\"}",
                "{\"name\": \"In the past\", \"expiresAt\": \"2020-01-01T00:00:00Z\"}",
                "{\"name\": \"Not a time\", \"expiresAt\": \"tomorrow\"}"
        )) {
            assertEquals(400, server.send("POST", "/api/me/api-keys", admin, body).statusCode(), body);
        }
        assertEquals(401, server.send("POST", "/api/me/api-keys", null, body("Not logged in", null).toString()).statusCode());
    }

    @NotNull
    private static JsonObject create(@NotNull String session, @NotNull String name, @Nullable Instant expiresAt) throws Exception {
        HttpResponse<String> response = server.send("POST", "/api/me/api-keys", session, body(name, expiresAt).toString());
        assertEquals(201, response.statusCode(), response.body());
        JsonObject key = json(response).getAsJsonObject();
        assertEquals(name, key.get("name").getAsString());
        return key;
    }

    @NotNull
    private static JsonObject body(@NotNull String name, @Nullable Instant expiresAt) {
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        body.addProperty("expiresAt", expiresAt != null ? expiresAt.toString() : null);
        return body;
    }

    @NotNull
    private static HttpResponse<String> refresh(@NotNull String token) throws Exception {
        return withKey("POST", "/api/playlists/" + playlistId + "/refresh", token, null, null);
    }

    @NotNull
    private static HttpResponse<String> withKey(@NotNull String method, @NotNull String path, @NotNull String token, @Nullable String session, @Nullable String body) throws Exception {
        return server.send(method, path, session, body, Map.of("Authorization", "Bearer " + token));
    }

    /**
     * @return one of the user's own keys, as they see it listed
     */
    @NotNull
    private static JsonObject listed(@NotNull String session, @NotNull String id) throws Exception {
        return find(json(server.get("/api/me/api-keys", session)).getAsJsonArray(), id);
    }

    @NotNull
    private static JsonObject find(@NotNull JsonArray items, @NotNull String id) {
        return items.asList().stream().map(JsonElement::getAsJsonObject).filter((item) -> item.get("id").getAsString().equals(id)).findFirst().orElseThrow();
    }

    @NotNull
    private static String id(@NotNull JsonObject key) {
        return key.get("id").getAsString();
    }

    @NotNull
    private static String token(@NotNull JsonObject key) {
        return key.get("token").getAsString();
    }

}
