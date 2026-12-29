package nl.noahvanderaa.kijkbuis;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static nl.noahvanderaa.kijkbuis.TestServer.json;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests what admins' scripts and services get from the watch history plugin in plugin-watchhistory.
 */
class WatchHistoryTest {

    private static final String HISTORY = "/api/plugins/watchhistory/routes/history";

    @TempDir
    static Path tempDir;
    private static TestServer server;
    private static String admin;
    private static String bob;
    private static String adminKey;

    @BeforeAll
    static void startServer() throws Exception {
        Path plugins = Files.createDirectories(tempDir.resolve("builtin-plugins"));
        for (String jar : System.getProperty("kijkbuis.builtin-plugins").split(File.pathSeparator)) {
            Files.copy(Path.of(jar), plugins.resolve(Path.of(jar).getFileName()));
        }
        server = TestServer.start(tempDir);
        admin = server.login("alice-1", "Alice", List.of("admins"));
        server.login("alice-2", "alice", List.of());
        bob = server.login("bob-1", "bob", List.of());
        adminKey = apiKey(admin);

        try (Connection users = server.app().database().connection();
             Connection connection = server.app().pluginManager().find("watchhistory").database().getConnection();
             Statement statement = connection.createStatement()) {
            String alice = userId(users, "alice-1");
            String newAlice = userId(users, "alice-2");
            String bobId = userId(users, "bob-1");
            for (String values : List.of(
                    "('before', '" + alice + "', 'c1', 'Before', 0, 1000, 0)",
                    "('start', '" + alice + "', 'c1', 'Across the start', 500, 1500, 0)",
                    "('bob', '" + bobId + "', 'c2', 'Bob', 1200, 1300, 0)",
                    "('new', '" + newAlice + "', 'c1', 'New account', 1600, 1700, 0)",
                    "('end', '" + alice + "', 'c1', 'Across the end', 1900, 2500, 1)",
                    "('after', '" + alice + "', 'c1', 'After', 2000, 3000, 0)")) {
                statement.executeUpdate("INSERT INTO playback_sessions (id, user_id, channel_id, channel_name, started_at, ended_at, flags) VALUES " + values);
            }
            statement.executeUpdate("INSERT INTO playback_session_programmes (playback_session_id, started_at, ended_at, name) VALUES "
                    + "('start', 900, 1500, 'Second'), ('start', 500, 900, 'First')");
        }
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    void givesTheSessionsOfAUserInARange() throws Exception {
        JsonArray sessions = sessions("?from=1000&to=2000&username=ALICE");
        assertEquals(List.of("Across the start", "New account", "Across the end"), channels(sessions), "Both accounts with the username count");

        JsonObject first = sessions.get(0).getAsJsonObject();
        assertEquals("Alice", first.get("username").getAsString());
        assertEquals("c1", first.get("channelId").getAsString());
        assertEquals(500, first.get("startedAt").getAsLong(), "Sessions aren't cut off");
        assertEquals(1500, first.get("endedAt").getAsLong());
        assertEquals("[{\"name\":\"First\",\"startedAt\":500,\"endedAt\":900},{\"name\":\"Second\",\"startedAt\":900,\"endedAt\":1500}]",
                sortedProgrammes(first));
        assertEquals(0, sessions.get(1).getAsJsonObject().getAsJsonArray("programmes").size());
    }

    @Test
    void givesEveryonesSessionsWithoutAUsername() throws Exception {
        JsonArray sessions = sessions("?from=1000&to=2000");
        assertEquals(List.of("Across the start", "Bob", "New account", "Across the end"), channels(sessions));
        assertEquals("bob", sessions.get(1).getAsJsonObject().get("username").getAsString());
    }

    @Test
    void tellsUnknownUsersFromOnesWithoutHistory() throws Exception {
        assertEquals(404, get(HISTORY + "?from=1000&to=2000&username=carol", adminKey).statusCode());
        assertEquals(0, sessions("?from=5000&to=6000&username=bob").size());
    }

    @Test
    void needsAValidRange() throws Exception {
        for (String query : List.of("", "?from=1000", "?from=2026-01-01&to=2000", "?from=2000&to=1000")) {
            assertEquals(400, get(HISTORY + query, adminKey).statusCode(), query);
        }
    }

    @Test
    void onlyAdminsSeeTheHistory() throws Exception {
        String url = HISTORY + "?from=1000&to=2000";
        assertEquals(401, get(url, null).statusCode());
        assertEquals(401, get(url, "kijkbuis_wrong").statusCode());
        assertEquals(403, get(url + "&username=bob", apiKey(bob)).statusCode());
        assertEquals(403, server.get(url, bob).statusCode());
        assertEquals(200, server.get(url, admin).statusCode(), "Being logged in works too");
    }

    @Test
    void leavesKijkbuisOwnRoutesAlone() throws Exception {
        assertEquals(404, get("/api/plugins/watchhistory/routes/nothing", adminKey).statusCode());
        assertEquals(200, server.get("/api/plugins/watchhistory/pages/watch-history", admin).statusCode());
        assertEquals(200, server.get("/api/plugins/watchhistory/icon", admin).statusCode());
    }

    @NotNull
    private static String apiKey(@NotNull String cookie) throws Exception {
        HttpResponse<String> response = server.send("POST", "/api/me/api-keys", cookie, "{\"name\":\"Test\"}");
        assertEquals(201, response.statusCode(), response.body());
        return json(response).getAsJsonObject().get("token").getAsString();
    }

    @NotNull
    private static JsonArray sessions(@NotNull String query) throws Exception {
        HttpResponse<String> response = get(HISTORY + query, adminKey);
        assertEquals(200, response.statusCode(), response.body());
        return json(response).getAsJsonObject().getAsJsonArray("sessions");
    }

    @NotNull
    private static List<String> channels(@NotNull JsonArray sessions) {
        return StreamSupport.stream(sessions.spliterator(), false).map((session) -> session.getAsJsonObject().get("channelName").getAsString()).toList();
    }

    /**
     * @return the session's programmes as JSON, with their fields in a fixed order
     */
    @NotNull
    private static String sortedProgrammes(@NotNull JsonObject session) {
        JsonArray programmes = new JsonArray();
        session.getAsJsonArray("programmes").forEach((item) -> {
            JsonObject programme = new JsonObject();
            for (String field : List.of("name", "startedAt", "endedAt")) {
                programme.add(field, item.getAsJsonObject().get(field));
            }
            programmes.add(programme);
        });
        return programmes.toString();
    }

    @NotNull
    private static HttpResponse<String> get(@NotNull String url, @Nullable String token) throws Exception {
        return server.send("GET", url, null, null, token != null ? Map.of("Authorization", "Bearer " + token) : Map.of());
    }

    @NotNull
    private static String userId(@NotNull Connection connection, @NotNull String subject) throws Exception {
        try (var statement = connection.prepareStatement("SELECT id FROM users WHERE oidc_subject = ?")) {
            statement.setString(1, subject);
            try (var resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getString("id");
            }
        }
    }

}
