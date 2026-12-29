package nl.noahvanderaa.kijkbuis;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import nl.noahvanderaa.kijkbuis.api.ui.Slot;
import nl.noahvanderaa.kijkbuis.plugin.LoadedPlugin;
import nl.noahvanderaa.kijkbuis.plugin.PluginManager;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import static nl.noahvanderaa.kijkbuis.TestServer.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loads the plugin in src/testPlugin like Kijkbuis loads any plugin that comes with it, next to jars that aren't plugins
 * it can load, and plugins that are off.
 */
class PluginTest {

    private static final Path TEST_PLUGIN = Path.of(System.getProperty("kijkbuis.test-plugin"));
    private static final String TEST_PLUGIN_MAIN = "nl.noahvanderaa.kijkbuis.testplugin.TestPlugin";
    /**
     * The Kijkbuis version plugins are made for, by its major and minor version, such as 1.0 for 1.0.0-SNAPSHOT
     */
    private static final String API_VERSION = KijkbuisApp.version().replaceFirst("^(\\d+\\.\\d+).*", "$1");
    private static final DateTimeFormatter XMLTV_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss Z").withZone(ZoneOffset.UTC);

    @TempDir
    static Path tempDir;
    private static MockPlaylistServer upstream;
    private static TestServer server;
    private static String viewer;
    private static String admin;
    private static String kid;
    private static final Map<String, String> channelIds = new HashMap<>();

    @BeforeAll
    static void startServers() throws Exception {
        // Built in, so they're on. Kijkbuis skips all but the first, but still starts.
        Path builtIn = Files.createDirectories(tempDir.resolve("builtin-plugins"));
        Files.copy(TEST_PLUGIN, builtIn.resolve("test-plugin.jar"));
        Files.copy(TEST_PLUGIN, builtIn.resolve("test-plugin2.jar"));
        writeJar(builtIn.resolve("missing-main.jar"), info("missing_main", "nl.example.Missing", API_VERSION));
        copyTestPlugin(builtIn.resolve("broken-migration.jar"), "broken_migration", Map.of(
                "migrations/2026-10-28_13-00_Broken.sql", "CREATE TABLE half_done (id TEXT); INSERT INTO nowhere VALUES (1);"));
        // Not built in, so they're off. The ones that aren't plugins Kijkbuis can load show up all the same.
        Path plugins = Files.createDirectories(tempDir.resolve("plugins"));
        copyTestPlugin(plugins.resolve("spare.jar"), "spare", Map.of());
        writeJar(plugins.resolve("no-info.jar"), null);
        writeJar(plugins.resolve("too-new.jar"), info("too_new", TEST_PLUGIN_MAIN, "99.0"));
        writeJar(plugins.resolve("bad-id.jar"), info("Bad ID", TEST_PLUGIN_MAIN, API_VERSION));
        Files.writeString(plugins.resolve("not-a-jar.jar"), "Not a jar");

        upstream = new MockPlaylistServer();
        upstream.serve("/channels.m3u", 200, """
                #EXTM3U
                #EXTINF:-1 tvg-id="live",Live
                %s
                #EXTINF:-1 tvg-id="blocked",Blocked
                %s
                """.formatted(upstream.url("/live.ts"), upstream.url("/blocked.ts")));
        Instant now = Instant.now();
        upstream.serve("/epg.xml", 200, """
                <tv>
                <programme channel="live" start="%1$s" stop="%2$s"><title>Live show</title></programme>
                <programme channel="blocked" start="%1$s" stop="%2$s"><title>Blocked show</title></programme>
                <programme channel="blocked" start="%2$s" stop="%3$s"><title>Blocked later</title></programme>
                </tv>
                """.formatted(XMLTV_TIME.format(now.minus(Duration.ofHours(1))), XMLTV_TIME.format(now.plus(Duration.ofHours(1))),
                XMLTV_TIME.format(now.plus(Duration.ofHours(2)))));

        server = TestServer.start(tempDir, """
                [plugins]
                allow-uploads = true
                """);
        admin = server.login("admin-1", "admin", List.of("admins"));
        viewer = server.login("viewer-1", "viewer", List.of());
        kid = server.login("kid-1", "kid", List.of("kids"));

        JsonObject body = new JsonObject();
        body.addProperty("name", "Plugin channels");
        body.addProperty("url", upstream.url("/channels.m3u"));
        body.addProperty("epgUrl", upstream.url("/epg.xml"));
        assertEquals(201, server.send("POST", "/api/playlists", admin, body.toString()).statusCode());
        awaitEpg();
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
    void onlyEnablesPluginsItCanLoad() {
        assertEquals(List.of("test"), server.app().pluginManager().plugins().stream().map((plugin) -> plugin.info().id()).toList());
    }

    @Test
    void adminsSeeEveryPluginKijkbuisFound() throws Exception {
        assertEquals(403, server.get("/api/plugins", viewer).statusCode());

        JsonObject list = json(server.get("/api/plugins", admin)).getAsJsonObject();
        assertTrue(list.get("uploadsAllowed").getAsBoolean());
        assertFalse(list.get("safeMode").getAsBoolean());
        Map<String, JsonObject> plugins = new LinkedHashMap<>();
        for (JsonElement element : list.getAsJsonArray("plugins")) {
            plugins.put(element.getAsJsonObject().get("file").getAsString(), element.getAsJsonObject());
        }
        assertEquals(List.of("broken-migration.jar", "missing-main.jar", "test-plugin.jar", "test-plugin2.jar",
                "bad-id.jar", "no-info.jar", "not-a-jar.jar", "spare.jar", "too-new.jar"), List.copyOf(plugins.keySet()), "Built-in plugins first");

        // ID, whether it's running, whether it's on, and what's wrong with it
        assertEquals(List.of("broken_migration", "false", "true", "it failed to start"), status(plugins.get("broken-migration.jar")));
        assertEquals(List.of("missing_main", "false", "true", "its main class nl.example.Missing doesn't exist"), status(plugins.get("missing-main.jar")));
        assertEquals(List.of("test", "true", "true", ""), status(plugins.get("test-plugin.jar")));
        assertEquals(List.of("", "false", "false", "a plugin with ID test is there already"), status(plugins.get("test-plugin2.jar")));
        assertEquals(List.of("", "false", "false", "its ID must be lowercase letters"), status(plugins.get("bad-id.jar")));
        assertEquals(List.of("", "false", "false", "it has no kijkbuis-plugin.json"), status(plugins.get("no-info.jar")));
        assertEquals("no-info.jar", plugins.get("no-info.jar").get("name").getAsString(), "Without a name, it's the jar's");
        assertEquals(List.of("", "false", "false", "it can't be read"), status(plugins.get("not-a-jar.jar")));
        assertEquals(List.of("spare", "false", "false", ""), status(plugins.get("spare.jar")), "Plugins that aren't built in are off to begin with");
        assertEquals(List.of("too_new", "false", "false", "it's made for Kijkbuis 99.0"), status(plugins.get("too-new.jar")));

        JsonObject plugin = plugins.get("test-plugin.jar");
        String iconUrl = plugin.get("iconUrl").getAsString();
        assertTrue(iconUrl.startsWith("/api/plugins/test/icon?v="), iconUrl);
        plugin.remove("iconUrl");
        plugin.remove("pages");
        assertEquals(JsonParser.parseString("""
                {"id": "test", "file": "test-plugin.jar", "name": "Test plugin", "version": "1.0.0", "apiVersion": "%s",
                    "description": "Blocks the channel named Blocked, and writes down what it sees.",
                    "builtIn": true, "running": true, "on": true, "removed": false, "problem": null}
                """.formatted(API_VERSION)), plugin);

        HttpResponse<String> icon = server.get(iconUrl, viewer);
        assertEquals(200, icon.statusCode());
        assertEquals("image/svg+xml", icon.headers().firstValue("content-type").orElseThrow());
        assertTrue(icon.headers().firstValue("content-security-policy").orElseThrow().contains("sandbox"), "SVGs can't run scripts");
        assertEquals("nosniff", icon.headers().firstValue("x-content-type-options").orElseThrow());
        assertTrue(icon.body().startsWith("<svg"));
        assertEquals(404, server.get("/api/plugins/nobody/icon", viewer).statusCode());
    }

    @Test
    void pluginsAddPagesForAdmins() throws Exception {
        JsonArray pages = plugin("test").getAsJsonArray("pages");
        assertEquals(JsonParser.parseString("""
                [{"id": "lookup", "title": "Lookup", "subPages": [{"id": "details", "title": "Details"}]},
                    {"id": "broken", "title": "Broken", "subPages": []}]
                """), pages);

        // Opened for the first time, so the plugin picks the defaults
        JsonArray components = lookup("").getAsJsonArray("components");
        assertEquals(JsonParser.parseString("""
                {"type": "filter", "submitLabel": "Show", "inputs": [
                    {"type": "number", "name": "days", "label": "Look back", "help": null, "value": 7, "min": 1, "max": 365, "unit": "days",
                        "required": false},
                    {"type": "text", "name": "who", "label": "User", "help": null, "value": "", "placeholder": "Anyone", "required": false,
                        "maxLength": null, "multiline": false},
                    {"type": "checkbox", "name": "onlyStops", "label": "Only stopped streams", "help": null, "value": false},
                    {"type": "dateRange", "name": "period", "label": "Between", "help": null, "value": null, "required": false}
                ]}
                """), components.get(0));
        assertEquals("Looking back 7 days", components.get(1).getAsJsonObject().get("text").getAsString());
        assertEquals("Any day in " + ZoneId.systemDefault(), components.get(4).getAsJsonObject().get("text").getAsString(),
                "Without a time zone from the browser, it's the server's");
        assertEquals(JsonParser.parseString("""
                {"type": "table", "columns": ["Who", "Days", "When", "Note"], "emptyText": null,
                    "rows": [["Anyone", 7, {"time": "2026-10-30T12:00:00Z"}, null]]}
                """), components.get(3), "Text and numbers as themselves, and times so they can be told apart from text");

        // What's filled in comes in the query, where everything is text
        components = lookup("?days=30&who=viewer&onlyStops=true").getAsJsonArray("components");
        assertEquals("Looking back 30 days for viewer", components.get(1).getAsJsonObject().get("text").getAsString());
        assertEquals(List.of("30", "\"viewer\"", "true", "null"), components.get(0).getAsJsonObject().getAsJsonArray("inputs").asList().stream()
                .map((input) -> input.getAsJsonObject().get("value").toString())
                .toList());
        assertEquals("Looking back 7 days", lookup("?days=lots").getAsJsonArray("components").get(1).getAsJsonObject().get("text").getAsString(),
                "Numbers that aren't count as not filled in");

        // Date ranges are days in the browser's time zone, which it sends along
        components = lookup("?period=2026-10-01..2026-10-07", Map.of("X-Time-Zone", "Europe/Amsterdam")).getAsJsonArray("components");
        assertEquals("Between 2026-09-30T22:00:00Z and 2026-10-07T22:00:00Z in Europe/Amsterdam", components.get(4).getAsJsonObject().get("text").getAsString());
        assertEquals(JsonParser.parseString("{\"from\": \"2026-10-01\", \"to\": \"2026-10-07\"}"),
                components.get(0).getAsJsonObject().getAsJsonArray("inputs").get(3).getAsJsonObject().get("value"));
        assertEquals("Any day in Europe/Amsterdam", lookup("?period=2026-10-07..2026-10-01", Map.of("X-Time-Zone", "Europe/Amsterdam"))
                .getAsJsonArray("components").get(4).getAsJsonObject().get("text").getAsString(), "Ranges that end before they start count as not filled in");
        assertEquals("Between 2026-10-01T00:00:00Z and 2026-10-02T00:00:00Z in " + ZoneId.of("UTC"), lookup("?period=2026-10-01..2026-10-01", Map.of("X-Time-Zone", "UTC"))
                .getAsJsonArray("components").get(4).getAsJsonObject().get("text").getAsString());
        assertEquals("Any day in " + ZoneId.systemDefault(), lookup("", Map.of("X-Time-Zone", "Mars/Olympus_Mons"))
                .getAsJsonArray("components").get(4).getAsJsonObject().get("text").getAsString(), "Unknown time zones fall back to the server's");

        assertEquals(403, server.get("/api/plugins/test/pages/lookup", viewer).statusCode());
        assertEquals(404, server.get("/api/plugins/test/pages/missing", admin).statusCode());
        assertEquals(404, server.get("/api/plugins/test/pages/details", admin).statusCode(), "Sub-pages are only below their page");
        assertEquals(404, server.get("/api/plugins/nobody/pages/lookup", admin).statusCode());
        HttpResponse<String> broken = server.get("/api/plugins/test/pages/broken", admin);
        assertEquals(500, broken.statusCode());
        assertEquals("Something went wrong while putting this page together", json(broken).getAsJsonObject().get("error").getAsString());
    }

    @Test
    void pagesCanHaveSubPages() throws Exception {
        HttpResponse<String> response = server.get("/api/plugins/test/pages/lookup/details", admin);
        assertEquals(200, response.statusCode(), response.body());
        JsonObject page = json(response).getAsJsonObject();
        assertEquals("lookup", page.get("parent").getAsString());
        assertEquals("Details", page.get("title").getAsString());
        assertEquals("Only on a sub-page", page.getAsJsonArray("sections").get(0).getAsJsonObject().getAsJsonArray("components").get(0).getAsJsonObject()
                .get("text").getAsString());

        assertEquals(403, server.get("/api/plugins/test/pages/lookup/details", viewer).statusCode());
        assertEquals(404, server.get("/api/plugins/test/pages/lookup/missing", admin).statusCode());
        assertEquals(404, server.get("/api/plugins/test/pages/broken/details", admin).statusCode(), "Sub-pages belong to one page");
    }

    @Test
    void adminsTurnPluginsOnAndOffForWhenKijkbuisStartsAgain() throws Exception {
        JsonObject spare = json(server.send("PATCH", "/api/plugins/spare", admin, "{\"on\": true}")).getAsJsonObject();
        assertTrue(spare.get("on").getAsBoolean());
        assertFalse(spare.get("running").getAsBoolean(), "It starts when Kijkbuis does");
        JsonObject test = json(server.send("PATCH", "/api/plugins/test", admin, "{\"on\": false}")).getAsJsonObject();
        assertFalse(test.get("on").getAsBoolean(), "Built-in plugins can be turned off too");
        assertTrue(test.get("running").getAsBoolean(), "It stops when Kijkbuis does");
        assertTrue(plugin("spare").get("on").getAsBoolean());

        assertEquals(200, server.send("PATCH", "/api/plugins/spare", admin, "{\"on\": false}").statusCode());
        assertEquals(200, server.send("PATCH", "/api/plugins/test", admin, "{\"on\": true}").statusCode());
        assertEquals(400, server.send("PATCH", "/api/plugins/spare", admin, "{\"on\": \"yes\"}").statusCode());
        assertEquals(404, server.send("PATCH", "/api/plugins/nobody", admin, "{\"on\": true}").statusCode());
        assertEquals(403, server.send("PATCH", "/api/plugins/spare", viewer, "{\"on\": true}").statusCode());
    }

    @Test
    void adminsUploadAndDeletePlugins() throws Exception {
        Path jar = tempDir.resolve("uploaded-source.jar");
        copyTestPlugin(jar, "uploaded", Map.of());
        byte[] bytes = Files.readAllBytes(jar);
        HttpResponse<String> response = server.sendBytes("POST", "/api/plugins", admin, bytes);
        assertEquals(201, response.statusCode(), response.body());
        JsonObject uploaded = json(response).getAsJsonObject();
        assertEquals("uploaded.jar", uploaded.get("file").getAsString());
        assertFalse(uploaded.get("on").getAsBoolean(), "Uploaded plugins are off until an admin turns them on");
        assertFalse(uploaded.get("builtIn").getAsBoolean());

        // Uploading it again replaces it, whatever its jar is called
        Path plugins = tempDir.resolve("plugins");
        Files.move(plugins.resolve("uploaded.jar"), plugins.resolve("older-version.jar"));
        assertEquals(201, server.sendBytes("POST", "/api/plugins", admin, bytes).statusCode());
        assertTrue(Files.exists(plugins.resolve("uploaded.jar")));
        assertFalse(Files.exists(plugins.resolve("older-version.jar")));

        assertUploadFails(Files.readAllBytes(TEST_PLUGIN), "Test plugin comes with Kijkbuis, so it can't be uploaded");
        assertUploadFails("Not a jar".getBytes(StandardCharsets.UTF_8), "That's not a plugin Kijkbuis can load: it can't be read");
        Path noMain = tempDir.resolve("no-main-source.jar");
        writeJar(noMain, info("no_main", "nl.example.Missing", API_VERSION));
        assertUploadFails(Files.readAllBytes(noMain), "That's not a plugin Kijkbuis can load: its main class nl.example.Missing isn't in it");
        assertEquals(403, server.sendBytes("POST", "/api/plugins", viewer, bytes).statusCode());
        assertFalse(Files.exists(plugins.resolve("no_main.jar")));

        HttpResponse<String> builtIn = server.send("DELETE", "/api/plugins/test", admin, null);
        assertEquals(409, builtIn.statusCode());
        assertEquals("Test plugin comes with Kijkbuis, so it can only be turned off", json(builtIn).getAsJsonObject().get("error").getAsString());
        assertEquals(403, server.send("DELETE", "/api/plugins/uploaded", viewer, null).statusCode());

        // Its data only goes when that's asked for too
        Files.createDirectories(plugins.resolve("uploaded"));
        Files.writeString(plugins.resolve("uploaded/data.txt"), "Data");
        assertEquals(204, server.send("DELETE", "/api/plugins/uploaded?data=true", admin, null).statusCode());
        assertFalse(Files.exists(plugins.resolve("uploaded.jar")));
        assertFalse(Files.exists(plugins.resolve("uploaded")));
        assertEquals(404, server.send("DELETE", "/api/plugins/uploaded", admin, null).statusCode());
    }

    @Test
    void choicesTakeEffectWhenKijkbuisStartsAgain(@TempDir Path dir) throws Exception {
        Files.copy(TEST_PLUGIN, Files.createDirectories(dir.resolve("builtin-plugins")).resolve("test-plugin.jar"));
        copyTestPlugin(Files.createDirectories(dir.resolve("plugins")).resolve("spare.jar"), "spare", Map.of());

        try (TestServer first = TestServer.start(dir)) {
            assertEquals(List.of("test"), running(first));
            String session = first.login("admin-1", "admin", List.of("admins"));
            assertEquals(403, first.sendBytes("POST", "/api/plugins", session, Files.readAllBytes(TEST_PLUGIN)).statusCode(),
                    "Uploads are off unless the config allows them");
            assertFalse(json(first.get("/api/plugins", session)).getAsJsonObject().get("uploadsAllowed").getAsBoolean());
            assertEquals(200, first.send("PATCH", "/api/plugins/spare", session, "{\"on\": true}").statusCode());
            assertEquals(200, first.send("PATCH", "/api/plugins/test", session, "{\"on\": false}").statusCode());
            assertEquals(List.of("test"), running(first), "Nothing changes until Kijkbuis starts again");
        }

        try (TestServer second = TestServer.start(dir)) {
            assertEquals(List.of("spare"), running(second));
            String session = second.login("admin-1", "admin", List.of("admins"));
            HttpResponse<String> data = second.send("DELETE", "/api/plugins/spare?data=true", session, null);
            assertEquals(409, data.statusCode(), "Its data can't go while it's running");
            assertEquals(204, second.send("DELETE", "/api/plugins/spare", session, null).statusCode());
            JsonObject spare = json(second.get("/api/plugins", session)).getAsJsonObject().getAsJsonArray("plugins").asList().stream()
                    .map(JsonElement::getAsJsonObject)
                    .filter((plugin) -> plugin.get("id").getAsString().equals("spare"))
                    .findFirst().orElseThrow();
            assertTrue(spare.get("running").getAsBoolean(), "It runs until Kijkbuis stops");
            assertTrue(spare.get("removed").getAsBoolean());
            assertTrue(spare.get("file").isJsonNull());
        }

        try (TestServer safe = TestServer.start(dir, "", "", true)) {
            assertEquals(List.of(), running(safe), "Safe mode starts no plugins, not even built-in ones that are on");
            String session = safe.login("admin-1", "admin", List.of("admins"));
            assertTrue(json(safe.get("/api/plugins", session)).getAsJsonObject().get("safeMode").getAsBoolean());
        }
    }

    @Test
    void pluginsAddPagesForViewers() throws Exception {
        assertEquals(JsonParser.parseString("""
                [{"plugin": "test", "id": "tonight", "title": "Tonight", "subPages": [{"id": "sports", "title": "Sports"}]}]
                """), json(server.get("/api/pages", viewer)));
        assertEquals(List.of("tonight", "kids"), json(server.get("/api/pages", kid)).getAsJsonArray().asList().stream()
                .map((page) -> page.getAsJsonObject().get("id").getAsString())
                .toList(), "The plugin says only kids see their page");
        assertEquals(401, server.send("GET", "/api/pages", null, null).statusCode());

        HttpResponse<String> response = server.get("/api/pages/test/tonight", viewer);
        assertEquals(200, response.statusCode(), response.body());
        JsonObject page = json(response).getAsJsonObject();
        assertEquals("Tonight", page.get("title").getAsString());
        assertTrue(page.get("parent").isJsonNull());
        JsonArray components = page.getAsJsonArray("sections").get(0).getAsJsonObject().getAsJsonArray("components");
        assertEquals("carousel", components.get(0).getAsJsonObject().get("layout").getAsString());
        JsonArray items = components.get(0).getAsJsonObject().getAsJsonArray("items");
        assertEquals("The news of the day", items.get(0).getAsJsonObject().get("description").getAsString());
        assertEquals("5f2b8d1e-4c3a-4b7e-9a61-0d8e2f7c1b34", items.get(0).getAsJsonObject().get("watch").getAsString());
        assertTrue(items.get(1).getAsJsonObject().get("watch").isJsonNull());
        assertEquals(JsonParser.parseString("""
                [["NPO 1", {"watch": "5f2b8d1e-4c3a-4b7e-9a61-0d8e2f7c1b34"}]]
                """), components.get(1).getAsJsonObject().getAsJsonArray("rows"), "Watch buttons can be told apart from text");

        response = server.get("/api/pages/test/tonight/sports", viewer);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("tonight", json(response).getAsJsonObject().get("parent").getAsString());

        assertEquals(200, server.get("/api/pages/test/kids", kid).statusCode());
        assertEquals(404, server.get("/api/pages/test/kids", viewer).statusCode(), "Pages someone may not see aren't there for them");
        assertEquals(404, server.get("/api/pages/test/kids", admin).statusCode(), "Not even for admins");
        assertEquals(404, server.get("/api/pages/test/lookup", admin).statusCode(), "Admin pages aren't pages for viewers");
        assertEquals(404, server.get("/api/plugins/test/pages/tonight", admin).statusCode(), "Nor the other way around");
        assertEquals(404, server.get("/api/pages/test/sports", viewer).statusCode(), "Sub-pages are only below their page");
    }

    @Test
    void pluginsOnlySeeTheApiAndTheJdk() {
        assertEquals(List.of("enabled test", "sees Kijkbuis: false", "sees Gson: false"), seen(testPlugin()).subList(0, 3));
    }

    @Test
    void pluginsCanScheduleTasks() throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(5));
        while (!seen(testPlugin()).contains("ticked 3 times")) {
            assertTrue(Instant.now().isBefore(deadline), "The task didn't run 3 times");
            Thread.sleep(50);
        }
    }

    @Test
    void pluginsCanStopStreamsFromStarting() throws Exception {
        HttpResponse<String> response = server.send("POST", "/api/streams", viewer, startJson("Blocked"));
        assertEquals(403, response.statusCode());
        assertEquals("The test plugin blocks this channel", json(response).getAsJsonObject().get("error").getAsString());

        List<String> seen = seen(testPlugin());
        assertTrue(seen.contains("start viewer Blocked auto cancelled"), seen.toString());
        assertTrue(seen.contains("on Blocked: Blocked show"), "Plugins can look up what's on: " + seen);
        assertTrue(seen.contains("now on Blocked: Blocked show, next: Blocked later"), seen.toString());
        assertTrue(seen.contains("found viewer (Test user viewer) with [], and null for an unknown ID"), "Plugins can look up users: " + seen);
        assertTrue(seen.contains("everyone: admin, kid, viewer"), "In order of their display names: " + seen);
        assertTrue(seen.contains("found channel Blocked, and null for an unknown ID"), "Plugins can look up channels: " + seen);
        assertTrue(seen.contains("channels: Live, Blocked, 2 for viewer"), "In the order of the playlist: " + seen);
        assertFalse(seen.stream().anyMatch((line) -> line.startsWith("started ") && line.endsWith(" Blocked")), "It never started");
    }

    @Test
    void pluginsHearWhyStreamsStopped() throws Exception {
        upstream.serveSample(tempDir, 12, "/live.ts", "testsrc2=size=320x240:rate=25", "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                "-pix_fmt", "yuv420p", "-c:a", "aac");

        String stoppedByViewer = startStream(viewer);
        assertEquals(204, server.send("DELETE", "/api/streams/" + stoppedByViewer, viewer, null).statusCode());
        String stoppedByAdmin = startStream(viewer);
        assertEquals(204, server.send("DELETE", "/api/streams/" + stoppedByAdmin, admin, null).statusCode());

        List<String> seen = seen(testPlugin());
        assertTrue(seen.contains("start viewer Live auto"), seen.toString());
        assertStartedThenStopped(seen, stoppedByViewer, "VIEWER");
        assertStartedThenStopped(seen, stoppedByAdmin, "ADMIN");

        // The plugin writes down what was watched in its database, with the programmes from the guide
        try (Connection connection = testPlugin().database().getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT reason, programmes FROM stops WHERE stream_id = ?")) {
            statement.setString(1, stoppedByViewer);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next());
                assertEquals("VIEWER", resultSet.getString("reason"));
                assertEquals("Live show", resultSet.getString("programmes"));
            }
        }
    }

    @Test
    void pluginsAddSectionsToPages() throws Exception {
        JsonArray sections = json(server.get("/api/ui/account", viewer)).getAsJsonArray();
        assertEquals(1, sections.size(), "The provider that throws is left out");
        JsonObject section = sections.get(0).getAsJsonObject();
        assertEquals("test", section.get("plugin").getAsString());
        assertEquals("Test plugin", section.get("title").getAsString());

        JsonArray components = section.getAsJsonArray("components");
        assertEquals(JsonParser.parseString("""
                {"type": "text", "text": "Hello, viewer"}
                """), components.get(0));
        assertEquals(JsonParser.parseString("""
                {"type": "stats", "stats": [{"label": "Streams stopped", "value": "42"}, {"label": "Watched", "value": "12 h"}]}
                """), components.get(1));
        assertEquals(JsonParser.parseString("""
                {"type": "list", "emptyText": "Nothing here", "layout": "rows", "items": [
                    {"title": "Live show", "subtitle": "Live", "description": null, "detail": "5 min", "time": "2026-10-28T20:00:00Z",
                        "imageUrl": "https://example.com/live.png", "watch": null},
                    {"title": "Sneaky", "subtitle": null, "description": null, "detail": null, "time": null, "imageUrl": null, "watch": null}
                ]}
                """), components.get(2), "Only http(s) images get through");
        assertEquals(JsonParser.parseString("""
                {"type": "form", "action": "/api/plugins/test/settings", "submitLabel": "Save settings", "successText": "Saved", "inputs": [
                    {"type": "text", "name": "note", "label": "Note", "help": "Shown nowhere", "value": "Hello", "placeholder": "Anything",
                        "required": false, "maxLength": 100, "multiline": false},
                    {"type": "number", "name": "days", "label": "Keep history for", "help": null, "value": 90, "min": 1, "max": 365, "unit": "days",
                        "required": true},
                    {"type": "checkbox", "name": "enabled", "label": "Keep a history", "help": null, "value": true},
                    {"type": "select", "name": "quality", "label": "Quality", "help": null, "value": "auto",
                        "options": [{"value": "auto", "label": "Auto"}, {"value": "low", "label": "Low"}]}
                ]}
                """), components.get(3), "Forms go to the plugin's endpoint, and selects start on an option they have");
        assertEquals(4, components.size(), "Filters only work on the plugin's own pages");
    }

    @Test
    void onlyAdminsSeeTheSectionsForAdmins() throws Exception {
        assertEquals(403, server.get("/api/ui/admin-overview", viewer).statusCode());
        JsonArray sections = json(server.get("/api/ui/admin-overview", admin)).getAsJsonArray();
        assertEquals(1, sections.size());
        assertEquals("Test plugin for admins", sections.get(0).getAsJsonObject().get("title").getAsString());

        assertEquals(404, server.get("/api/ui/nowhere", viewer).statusCode());
        assertEquals(401, server.get("/api/ui/account", null).statusCode());
    }

    @Test
    void pluginsSaveTheirForms() throws Exception {
        // As the admin, so the viewer's form keeps the values pluginsAddSectionsToPages expects
        HttpResponse<String> saved = server.send("POST", "/api/plugins/test/settings", admin, """
                {"note": "Changed", "days": 30, "enabled": false, "quality": "low"}
                """);
        assertEquals(204, saved.statusCode(), saved.body());

        List<JsonElement> values = settingsForm(admin).getAsJsonArray("inputs").asList().stream()
                .map((input) -> input.getAsJsonObject().get("value"))
                .toList();
        assertEquals(JsonParser.parseString("[\"Changed\", 30, false, \"low\"]").getAsJsonArray().asList(), values,
                "The section shows what was saved");
    }

    @Test
    void pluginsSayWhatsWrongWithAForm() throws Exception {
        for (String days : List.of("1000", "\"30\"", "1.5", "null", "99999999999999999999")) {
            HttpResponse<String> refused = server.send("POST", "/api/plugins/test/settings", admin, "{\"days\": " + days + ", \"quality\": \"low\"}");
            assertEquals(400, refused.statusCode(), days);
            assertEquals("Keep history for must be between 1 and 365 days", json(refused).getAsJsonObject().get("error").getAsString(), days);
        }
        assertEquals(400, server.send("POST", "/api/plugins/test/settings", admin, "Not JSON").statusCode());
    }

    @Test
    void formsOnlyGoToActionsAPluginHandles() throws Exception {
        assertEquals(204, server.send("POST", "/api/plugins/test/history/clear", viewer, "{}").statusCode(), "Actions can have slashes");
        assertTrue(seen(testPlugin()).contains("cleared by viewer"));

        assertEquals(404, server.send("POST", "/api/plugins/test/history", viewer, "{}").statusCode());
        assertEquals(404, server.send("POST", "/api/plugins/test/", viewer, "{}").statusCode());
        assertEquals(404, server.send("POST", "/api/plugins/nobody/settings", viewer, "{}").statusCode());
        assertEquals(401, server.send("POST", "/api/plugins/test/settings", null, "{}").statusCode());

        HttpResponse<String> broken = server.send("POST", "/api/plugins/test/broken", viewer, "{}");
        assertEquals(500, broken.statusCode());
        assertEquals("Something went wrong while saving this", json(broken).getAsJsonObject().get("error").getAsString());
    }

    @Test
    void pluginsAddRoutes() throws Exception {
        assertEquals(401, server.get("/api/plugins/test/routes/echo/values?text=a", null).statusCode());
        HttpResponse<String> response = server.get("/api/plugins/test/routes/echo/values?text=%C3%A9%22", viewer);
        assertEquals(200, response.statusCode());
        assertEquals("{\"values\":[\"viewer\",\"é\\\"\",42,1.5,true,null,[]]}", response.body());

        HttpResponse<String> refused = server.get("/api/plugins/test/routes/echo/values", viewer);
        assertEquals(422, refused.statusCode());
        assertEquals("text is missing", json(refused).getAsJsonObject().get("error").getAsString());

        HttpResponse<String> broken = server.get("/api/plugins/test/routes/broken", viewer);
        assertEquals(500, broken.statusCode());
        assertEquals("Something went wrong while handling this request", json(broken).getAsJsonObject().get("error").getAsString());
    }

    @Test
    void pluginsGetADatabaseOfTheirOwn() throws Exception {
        assertTrue(Files.isRegularFile(tempDir.resolve("plugins/test/test.db")));
        try (Connection connection = testPlugin().database().getConnection()) {
            assertTrue(tables(connection).contains("stops"));
        }
        try (Connection connection = server.app().database().connection()) {
            assertFalse(tables(connection).contains("stops"), "Kijkbuis' own database is left alone");
        }
    }

    @Test
    void failedMigrationsLeaveNothingBehind() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + tempDir.resolve("plugins/broken_migration/broken_migration.db"))) {
            assertEquals(List.of(), tables(connection), "The migrations that did work are rolled back too");
        }
    }

    @Test
    void keepsPluginDataAcrossRestarts(@TempDir Path dir) throws Exception {
        // Built in, so it's on
        Files.createDirectories(dir.resolve("builtin-plugins"));
        Files.copy(TEST_PLUGIN, dir.resolve("builtin-plugins/test-plugin.jar"));
        try (TestServer first = TestServer.start(dir);
             Connection connection = first.app().pluginManager().plugins().getFirst().database().getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO stops (stream_id, reason, programmes) VALUES ('kept', 'VIEWER', '')");
        }

        // The migration doesn't run again, which would fail now that the table exists
        try (TestServer second = TestServer.start(dir);
             Connection connection = second.app().pluginManager().plugins().getFirst().database().getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT stream_id FROM stops")) {
            assertTrue(resultSet.next());
            assertEquals("kept", resultSet.getString("stream_id"));
        }
    }

    @Test
    void disablesPluginsWhenKijkbuisStops(@TempDir Path dir) throws Exception {
        // Built in, so it's on
        Files.createDirectories(dir.resolve("builtin-plugins"));
        Files.copy(TEST_PLUGIN, dir.resolve("builtin-plugins/test-plugin.jar"));
        LoadedPlugin plugin;
        TestServer other = TestServer.start(dir);
        try (other) {
            plugin = other.app().pluginManager().plugins().getFirst();
            assertFalse(seen(plugin).contains("disabled"));
        }
        assertEquals("disabled", seen(plugin).getLast(), "Tasks are cancelled first");
        assertFalse(seen(plugin).contains("waited an hour"));
        User someone = new User(UUID.randomUUID(), "someone", "Someone", Set.of(), Set.of());
        assertEquals(List.of(), other.app().uiRegistry().sections(Slot.ACCOUNT, someone), "Its sections are gone");
    }

    /**
     * Checks that the test plugin heard the stream started, and then that it stopped and why.
     */
    private static void assertStartedThenStopped(@NotNull List<String> seen, @NotNull String streamId, @NotNull String reason) {
        int started = seen.indexOf("started " + streamId + " Live");
        assertTrue(started >= 0, "Started: " + seen);
        assertTrue(seen.indexOf("stop " + streamId + " Live " + reason) > started, "Then stopped: " + seen);
    }

    /**
     * Waits until the EPG is imported, which happens in the background after adding the playlist.
     */
    private static void awaitEpg() throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (true) {
            boolean imported = true;
            for (JsonElement element : json(server.get("/api/channels", viewer)).getAsJsonArray()) {
                JsonObject channel = element.getAsJsonObject();
                channelIds.put(channel.get("name").getAsString(), channel.get("id").getAsString());
                imported &= !channel.get("now").isJsonNull();
            }
            if (imported) {
                return;
            }
            assertTrue(Instant.now().isBefore(deadline), "The EPG wasn't imported in time");
            Thread.sleep(100);
        }
    }

    /**
     * @return the stream's ID
     */
    @NotNull
    private static String startStream(@NotNull String session) throws Exception {
        HttpResponse<String> response = server.send("POST", "/api/streams", session, startJson("Live"));
        assertEquals(201, response.statusCode(), response.body());
        return json(response).getAsJsonObject().get("id").getAsString();
    }

    @NotNull
    private static String startJson(@NotNull String channelName) {
        JsonObject body = new JsonObject();
        body.addProperty("channelId", channelIds.get(channelName));
        return body.toString();
    }

    /**
     * @return the section on the test plugin's lookup page, as an admin sees it
     */
    @NotNull
    private static JsonObject lookup(@NotNull String query) throws Exception {
        return lookup(query, Map.of());
    }

    /**
     * @param headers what else the browser sends, such as its time zone
     */
    @NotNull
    private static JsonObject lookup(@NotNull String query, @NotNull Map<String, String> headers) throws Exception {
        HttpResponse<String> response = server.send("GET", "/api/plugins/test/pages/lookup" + query, admin, null, headers);
        assertEquals(200, response.statusCode(), response.body());
        JsonObject page = json(response).getAsJsonObject();
        assertEquals("Lookup", page.get("title").getAsString());
        return page.getAsJsonArray("sections").get(0).getAsJsonObject();
    }

    /**
     * @return the test plugin's settings form, as the user sees it on their account page
     */
    @NotNull
    private static JsonObject settingsForm(@NotNull String session) throws Exception {
        JsonArray sections = json(server.get("/api/ui/account", session)).getAsJsonArray();
        return sections.get(0).getAsJsonObject().getAsJsonArray("components").get(3).getAsJsonObject();
    }

    @NotNull
    private static LoadedPlugin testPlugin() {
        return server.app().pluginManager().plugins().getFirst();
    }

    /**
     * @return what the test plugin saw so far
     */
    @SuppressWarnings("unchecked")
    @NotNull
    private static List<String> seen(@NotNull LoadedPlugin plugin) {
        return ((Supplier<List<String>>) plugin.instance()).get();
    }

    @NotNull
    private static List<String> tables(@NotNull Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")) {
            List<String> tables = new ArrayList<>();
            while (resultSet.next()) {
                tables.add(resultSet.getString("name"));
            }
            return tables;
        }
    }

    /**
     * @param info the kijkbuis-plugin.json to put in it, if any
     */
    /**
     * @return a plugin as admins see it, by its ID
     */
    @NotNull
    private static JsonObject plugin(@NotNull String id) throws Exception {
        return json(server.get("/api/plugins", admin)).getAsJsonObject().getAsJsonArray("plugins").asList().stream()
                .map(JsonElement::getAsJsonObject)
                .filter((plugin) -> !plugin.get("id").isJsonNull() && plugin.get("id").getAsString().equals(id))
                .findFirst().orElseThrow();
    }

    /**
     * @return a plugin's ID, whether it's running, whether it's on, and the start of what's wrong with it, as text, with
     * an empty one for null
     */
    @NotNull
    private static List<String> status(@NotNull JsonObject plugin) {
        String problem = plugin.get("problem").isJsonNull() ? "" : plugin.get("problem").getAsString();
        String start = List.of("it failed to start", "its main class nl.example.Missing doesn't exist", "a plugin with ID test is there already",
                "its ID must be lowercase letters", "it has no kijkbuis-plugin.json", "it can't be read", "it's made for Kijkbuis 99.0").stream()
                .filter(problem::startsWith).findFirst().orElse(problem);
        return List.of(plugin.get("id").isJsonNull() ? "" : plugin.get("id").getAsString(), plugin.get("running").toString(), plugin.get("on").toString(), start);
    }

    @NotNull
    private static List<String> running(@NotNull TestServer server) {
        return server.app().pluginManager().plugins().stream().map((plugin) -> plugin.info().id()).toList();
    }

    private static void assertUploadFails(byte @NotNull [] jar, @NotNull String error) throws Exception {
        HttpResponse<String> response = server.sendBytes("POST", "/api/plugins", admin, jar);
        assertEquals(400, response.statusCode(), response.body());
        String message = json(response).getAsJsonObject().get("error").getAsString();
        assertTrue(message.startsWith(error), message);
    }

    private static void writeJar(@NotNull Path path, @Nullable String info) throws IOException {
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path))) {
            jar.putNextEntry(new JarEntry(info != null ? PluginManager.INFO_FILE : "README.txt"));
            jar.write((info != null ? info : "Not a plugin").getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Copies the test plugin under another ID, with extra files in its jar.
     */
    private static void copyTestPlugin(@NotNull Path path, @NotNull String id, @NotNull Map<String, String> extraFiles) throws IOException {
        try (JarFile source = new JarFile(TEST_PLUGIN.toFile());
             JarOutputStream jar = new JarOutputStream(Files.newOutputStream(path))) {
            for (JarEntry entry : Collections.list(source.entries())) {
                jar.putNextEntry(new JarEntry(entry.getName()));
                if (entry.getName().equals(PluginManager.INFO_FILE)) {
                    jar.write(info(id, TEST_PLUGIN_MAIN, API_VERSION).getBytes(StandardCharsets.UTF_8));
                } else {
                    try (InputStream in = source.getInputStream(entry)) {
                        in.transferTo(jar);
                    }
                }
            }
            for (Map.Entry<String, String> file : extraFiles.entrySet()) {
                jar.putNextEntry(new JarEntry(file.getKey()));
                jar.write(file.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    @NotNull
    private static String info(@NotNull String id, @NotNull String main, @NotNull String apiVersion) {
        JsonObject json = new JsonObject();
        json.addProperty("id", id);
        json.addProperty("name", "Not loaded");
        json.addProperty("version", "1.0.0");
        json.addProperty("main", main);
        json.addProperty("apiVersion", apiVersion);
        return json.toString();
    }

}
