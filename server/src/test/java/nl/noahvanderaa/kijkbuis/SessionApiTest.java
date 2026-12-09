package nl.noahvanderaa.kijkbuis;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import nl.noahvanderaa.kijkbuis.http.AuthCookies;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static nl.noahvanderaa.kijkbuis.TestServer.cookie;
import static nl.noahvanderaa.kijkbuis.TestServer.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionApiTest {

    private static final String FIREFOX_ON_MAC = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:133.0) Gecko/20100101 Firefox/133.0";
    private static final String SAFARI_ON_IPHONE = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1";

    @TempDir
    static Path tempDir;
    private static TestServer server;

    @BeforeAll
    static void startServer() throws Exception {
        server = TestServer.start(tempDir);
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    void listsOnlyTheUsersOwnSessions() throws Exception {
        String laptop = server.login("sessions-1", "alice", List.of(), FIREFOX_ON_MAC);
        Thread.sleep(10L);
        String phone = server.login("sessions-1", "alice", List.of(), SAFARI_ON_IPHONE);
        server.login("sessions-2", "bob", List.of(), FIREFOX_ON_MAC);

        JsonArray sessions = sessions(phone);
        assertEquals(2, sessions.size(), sessions.toString());

        // The most recently used first, which is the one asking
        JsonObject onPhone = sessions.get(0).getAsJsonObject();
        assertTrue(onPhone.get("current").getAsBoolean());
        assertEquals("Safari", onPhone.get("browser").getAsString());
        assertEquals("iOS", onPhone.get("os").getAsString());

        JsonObject onLaptop = sessions.get(1).getAsJsonObject();
        assertFalse(onLaptop.get("current").getAsBoolean());
        assertEquals("Firefox", onLaptop.get("browser").getAsString());
        assertEquals("macOS", onLaptop.get("os").getAsString());
        assertEquals(currentSessionId(laptop), onLaptop.get("id").getAsString());
        assertTrue(Instant.parse(onLaptop.get("expiresAt").getAsString()).isAfter(Instant.parse(onLaptop.get("createdAt").getAsString())));
    }

    @Test
    void unknownBrowsersAreListedWithoutName() throws Exception {
        String session = server.login("sessions-3", "carol", List.of(), "curl/8.7.1");
        JsonObject listed = sessions(session).get(0).getAsJsonObject();
        assertTrue(listed.get("browser").isJsonNull());
        assertTrue(listed.get("os").isJsonNull());
    }

    @Test
    void signsOutOneSession() throws Exception {
        String laptop = server.login("sessions-4", "dave", List.of(), FIREFOX_ON_MAC);
        String phone = server.login("sessions-4", "dave", List.of(), SAFARI_ON_IPHONE);
        String laptopId = currentSessionId(laptop);

        HttpResponse<String> response = server.send("DELETE", "/api/me/sessions/" + laptopId, phone, null);
        assertEquals(204, response.statusCode(), response.body());
        assertFalse(response.headers().allValues("set-cookie").stream().anyMatch((header) -> header.startsWith(AuthCookies.SESSION + "=")),
                "The phone stays logged in");
        assertEquals(401, server.get("/api/me", laptop).statusCode());
        assertEquals(200, server.get("/api/me", phone).statusCode());
        assertEquals(1, sessions(phone).size());

        assertEquals(404, server.send("DELETE", "/api/me/sessions/" + laptopId, phone, null).statusCode());
    }

    @Test
    void cannotSignOutSomeoneElsesSession() throws Exception {
        String erin = server.login("sessions-5", "erin", List.of());
        String mallory = server.login("sessions-6", "mallory", List.of("admins"));

        // Not even admins, who sign people out from the list of users instead
        assertEquals(404, server.send("DELETE", "/api/me/sessions/" + currentSessionId(erin), mallory, null).statusCode());
        assertEquals(200, server.get("/api/me", erin).statusCode());
    }

    @Test
    void signingOutTheCurrentSessionLogsOut() throws Exception {
        String session = server.login("sessions-7", "frank", List.of());

        HttpResponse<String> response = server.send("DELETE", "/api/me/sessions/" + currentSessionId(session), session, null);
        assertEquals(204, response.statusCode(), response.body());
        assertEquals("", cookie(response, AuthCookies.SESSION));
        assertEquals(401, server.get("/api/me", session).statusCode());
    }

    @Test
    void signsOutEverywhereElse() throws Exception {
        String laptop = server.login("sessions-8", "grace", List.of());
        String phone = server.login("sessions-8", "grace", List.of());
        String tv = server.login("sessions-8", "grace", List.of());
        String other = server.login("sessions-9", "heidi", List.of());

        assertEquals(204, server.send("DELETE", "/api/me/sessions", phone, null).statusCode());
        assertEquals(401, server.get("/api/me", laptop).statusCode());
        assertEquals(401, server.get("/api/me", tv).statusCode());
        assertEquals(200, server.get("/api/me", phone).statusCode());
        assertEquals(200, server.get("/api/me", other).statusCode(), "Other users stay logged in");

        JsonArray left = sessions(phone);
        assertEquals(1, left.size());
        assertTrue(left.get(0).getAsJsonObject().get("current").getAsBoolean());
    }

    @Test
    void requestsUpdateWhenSessionsWereLastUsed() throws Exception {
        String laptop = server.login("sessions-10", "ivan", List.of());
        String phone = server.login("sessions-10", "ivan", List.of());
        String laptopId = currentSessionId(laptop);
        Thread.sleep(10L);
        assertEquals(200, server.get("/api/me", laptop).statusCode());

        JsonObject listed = listedSession(phone, laptopId);
        Instant usedAt = Instant.parse(listed.get("lastSeenAt").getAsString());
        assertTrue(usedAt.isAfter(Instant.parse(listed.get("createdAt").getAsString())), "Used after logging in, before it's saved");

        server.app().lastSeenTracker().flush();
        assertEquals(usedAt.toString(), listedSession(phone, laptopId).get("lastSeenAt").getAsString(), "Still used then once it's saved");
    }

    @Test
    void requiresLogin() throws Exception {
        assertEquals(401, server.get("/api/me/sessions", null).statusCode());
        assertEquals(401, server.send("DELETE", "/api/me/sessions", null, null).statusCode());
    }

    @NotNull
    private static JsonArray sessions(@NotNull String sessionCookie) throws Exception {
        HttpResponse<String> response = server.get("/api/me/sessions", sessionCookie);
        assertEquals(200, response.statusCode(), response.body());
        return json(response).getAsJsonArray();
    }

    @NotNull
    private static JsonObject listedSession(@NotNull String sessionCookie, @NotNull String id) throws Exception {
        for (JsonElement session : sessions(sessionCookie)) {
            if (session.getAsJsonObject().get("id").getAsString().equals(id)) {
                return session.getAsJsonObject();
            }
        }
        throw new AssertionError("Session " + id + " is not listed");
    }

    /**
     * @return the ID of the session the cookie belongs to, as its own list of sessions says
     */
    @NotNull
    private static String currentSessionId(@NotNull String sessionCookie) throws Exception {
        for (JsonElement session : sessions(sessionCookie)) {
            if (session.getAsJsonObject().get("current").getAsBoolean()) {
                return session.getAsJsonObject().get("id").getAsString();
            }
        }
        throw new AssertionError("No session is marked as the current one");
    }

}
