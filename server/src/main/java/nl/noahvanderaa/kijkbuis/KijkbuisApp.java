package nl.noahvanderaa.kijkbuis;

import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.predicate.Predicates;
import io.undertow.server.HttpHandler;
import io.undertow.server.RoutingHandler;
import io.undertow.server.handlers.BlockingHandler;
import io.undertow.server.handlers.encoding.ContentEncodingRepository;
import io.undertow.server.handlers.encoding.EncodingHandler;
import io.undertow.server.handlers.encoding.GzipEncodingProvider;
import io.undertow.util.Methods;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.auth.ApiKeyManager;
import nl.noahvanderaa.kijkbuis.auth.LastSeenTracker;
import nl.noahvanderaa.kijkbuis.auth.OidcClient;
import nl.noahvanderaa.kijkbuis.auth.SessionManager;
import nl.noahvanderaa.kijkbuis.channel.ChannelManager;
import nl.noahvanderaa.kijkbuis.channel.LogoCache;
import nl.noahvanderaa.kijkbuis.config.KijkbuisConfig;
import nl.noahvanderaa.kijkbuis.database.Database;
import nl.noahvanderaa.kijkbuis.epg.EpgManager;
import nl.noahvanderaa.kijkbuis.http.ErrorHandler;
import nl.noahvanderaa.kijkbuis.http.FrontendHandler;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.apikey.CreateApiKeyHandler;
import nl.noahvanderaa.kijkbuis.http.handler.apikey.ListApiKeysHandler;
import nl.noahvanderaa.kijkbuis.http.handler.apikey.ListOwnApiKeysHandler;
import nl.noahvanderaa.kijkbuis.http.handler.apikey.RevokeApiKeyHandler;
import nl.noahvanderaa.kijkbuis.http.handler.auth.CallbackHandler;
import nl.noahvanderaa.kijkbuis.http.handler.auth.LoginHandler;
import nl.noahvanderaa.kijkbuis.http.handler.auth.LogoutHandler;
import nl.noahvanderaa.kijkbuis.http.handler.channel.GetChannelHandler;
import nl.noahvanderaa.kijkbuis.http.handler.channel.GetChannelLogoHandler;
import nl.noahvanderaa.kijkbuis.http.handler.channel.GetGuideHandler;
import nl.noahvanderaa.kijkbuis.http.handler.channel.ListChannelsHandler;
import nl.noahvanderaa.kijkbuis.http.handler.channel.UpdateChannelHandler;
import nl.noahvanderaa.kijkbuis.http.handler.playlist.CreatePlaylistHandler;
import nl.noahvanderaa.kijkbuis.http.handler.playlist.DeletePlaylistHandler;
import nl.noahvanderaa.kijkbuis.http.handler.playlist.GetPlaylistHandler;
import nl.noahvanderaa.kijkbuis.http.handler.playlist.ListEpgChannelsHandler;
import nl.noahvanderaa.kijkbuis.http.handler.playlist.ListPlaylistsHandler;
import nl.noahvanderaa.kijkbuis.http.handler.playlist.RefreshPlaylistHandler;
import nl.noahvanderaa.kijkbuis.http.handler.playlist.UpdatePlaylistHandler;
import nl.noahvanderaa.kijkbuis.http.handler.plugin.GetPluginIconHandler;
import nl.noahvanderaa.kijkbuis.http.handler.plugin.DeletePluginHandler;
import nl.noahvanderaa.kijkbuis.http.handler.plugin.ListPluginsHandler;
import nl.noahvanderaa.kijkbuis.http.handler.plugin.PluginRouteHandler;
import nl.noahvanderaa.kijkbuis.http.handler.plugin.UpdatePluginHandler;
import nl.noahvanderaa.kijkbuis.http.handler.plugin.UploadPluginHandler;
import nl.noahvanderaa.kijkbuis.http.handler.session.ListSessionsHandler;
import nl.noahvanderaa.kijkbuis.http.handler.session.SignOutOtherSessionsHandler;
import nl.noahvanderaa.kijkbuis.http.handler.session.SignOutSessionHandler;
import nl.noahvanderaa.kijkbuis.http.handler.stream.GetStreamFileHandler;
import nl.noahvanderaa.kijkbuis.http.handler.stream.ListProfilesHandler;
import nl.noahvanderaa.kijkbuis.http.handler.stream.ListStreamsHandler;
import nl.noahvanderaa.kijkbuis.http.handler.stream.StartStreamHandler;
import nl.noahvanderaa.kijkbuis.http.handler.stream.StopStreamHandler;
import nl.noahvanderaa.kijkbuis.http.handler.ui.GetPluginPageHandler;
import nl.noahvanderaa.kijkbuis.http.handler.ui.ListSectionsHandler;
import nl.noahvanderaa.kijkbuis.http.handler.ui.ListViewerPagesHandler;
import nl.noahvanderaa.kijkbuis.http.handler.ui.SubmitFormHandler;
import nl.noahvanderaa.kijkbuis.http.handler.user.GetCurrentUserHandler;
import nl.noahvanderaa.kijkbuis.http.handler.user.ListUsersHandler;
import nl.noahvanderaa.kijkbuis.http.handler.user.SignOutUserHandler;
import nl.noahvanderaa.kijkbuis.net.UpstreamClient;
import nl.noahvanderaa.kijkbuis.playlist.PlaylistManager;
import nl.noahvanderaa.kijkbuis.plugin.EventBus;
import nl.noahvanderaa.kijkbuis.plugin.PluginManager;
import nl.noahvanderaa.kijkbuis.plugin.PluginStates;
import nl.noahvanderaa.kijkbuis.plugin.RouteRegistry;
import nl.noahvanderaa.kijkbuis.plugin.UiRegistry;
import nl.noahvanderaa.kijkbuis.stream.StreamManager;
import nl.noahvanderaa.kijkbuis.task.CleanupExpiredSessionsTask;
import nl.noahvanderaa.kijkbuis.task.FlushLastSeenTask;
import nl.noahvanderaa.kijkbuis.task.RefreshPlaylistsTask;
import nl.noahvanderaa.kijkbuis.task.StopIdleStreamsTask;
import nl.noahvanderaa.kijkbuis.user.UserManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class KijkbuisApp {

    private static final Logger LOGGER = LogManager.getLogger(KijkbuisApp.class);
    private static final String VERSION = readVersion();
    private final Database database = new Database();
    private final UpstreamClient upstream = new UpstreamClient();
    private final LogoCache logoCache = new LogoCache(this.upstream);
    private final EventBus eventBus = new EventBus();
    private final UiRegistry uiRegistry = new UiRegistry();
    private final RouteRegistry routeRegistry = new RouteRegistry();
    private KijkbuisConfig config;
    private LastSeenTracker lastSeenTracker;
    private UserManager userManager;
    private SessionManager sessionManager;
    private ApiKeyManager apiKeyManager;
    private OidcClient oidcClient;
    private ChannelManager channelManager;
    private EpgManager epgManager;
    private PlaylistManager playlistManager;
    private StreamManager streamManager;
    private PluginManager pluginManager;
    private ScheduledExecutorService scheduler;
    private Undertow server;

    public static void main(String[] args) {
        KijkbuisApp app = new KijkbuisApp();
        // Child processes outlive the JVM, so make sure ffmpeg gets stopped
        Runtime.getRuntime().addShutdownHook(new Thread(app::stop, "Kijkbuis shutdown"));
        try {
            app.start(Path.of(args.length > 0 ? args[0] : "kijkbuis.toml"), builtInPluginsDirectory(),
                    Boolean.parseBoolean(System.getenv("KIJKBUIS_SAFE_MODE")));
        } catch (Exception ex) {
            LOGGER.error("Kijkbuis failed to start", ex);
            System.exit(1);
        }
    }

    /**
     * @return the directory with the plugins that come with Kijkbuis: builtin-plugins in the directory it's installed in,
     * next to the lib directory with its jars. Null when it isn't run from an installation, such as from an IDE.
     */
    @Nullable
    static Path builtInPluginsDirectory() {
        try {
            Path code = Path.of(KijkbuisApp.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path lib = code.getParent();
            if (Files.isRegularFile(code) && lib != null && lib.getFileName().toString().equals("lib") && lib.getParent() != null) {
                return lib.getParent().resolve("builtin-plugins");
            }
        } catch (URISyntaxException | SecurityException | NullPointerException ex) {
            LOGGER.warn("Can't tell where Kijkbuis is installed, so it starts without built-in plugins", ex);
        }
        return null;
    }

    /**
     * @param builtInPlugins the directory with the plugins that come with Kijkbuis, or null if there's none
     * @param safeMode       whether to start without any plugins, for when one keeps Kijkbuis from working
     */
    void start(@NotNull Path configPath, @Nullable Path builtInPlugins, boolean safeMode) throws Exception {
        LOGGER.info("This program is licensed under the GNU GPLv3 and comes with ABSOLUTELY NO WARRANTY. See LICENSE for more details.");
        LOGGER.info("Kijkbuis {} is getting ready...", VERSION);

        LOGGER.info("Loading config from {}...", configPath.toAbsolutePath());
        this.config = KijkbuisConfig.load(configPath);

        this.database.initialize(Path.of(this.config.database().path()));
        this.lastSeenTracker = new LastSeenTracker(this.database);
        this.userManager = new UserManager(this.database, this.config.auth(), this.lastSeenTracker);
        this.sessionManager = new SessionManager(this.database, this.userManager, this.config.auth().sessionLifetime(), this.lastSeenTracker);
        this.apiKeyManager = new ApiKeyManager(this.database);
        this.channelManager = new ChannelManager(this.database);
        this.epgManager = new EpgManager(this.database, this.upstream);
        this.playlistManager = new PlaylistManager(this.database, this.channelManager, this.epgManager, this.upstream);
        this.streamManager = new StreamManager(this.config.streaming(), this.config.transcoding(), this.eventBus);
        this.streamManager.initialize();

        // Before anything happens, so plugins hear about all of it
        LOGGER.info("Loading plugins...");
        this.pluginManager = new PluginManager(builtInPlugins, configPath.toAbsolutePath().resolveSibling("plugins"), VERSION, safeMode,
                new PluginStates(this.database), this.eventBus, this.uiRegistry, this.routeRegistry, this.epgManager, this.channelManager, this.userManager);
        this.pluginManager.enableAll();

        LOGGER.info("Discovering identity provider...");
        this.oidcClient = new OidcClient(this.config.auth(), URI.create(this.config.server().publicUrl() + "/api/auth/callback"));
        this.oidcClient.tryDiscover();

        LOGGER.info("Scheduling repeating tasks...");
        this.scheduler = Executors.newSingleThreadScheduledExecutor();
        this.scheduler.scheduleAtFixedRate(new CleanupExpiredSessionsTask(this), 1L, 60L, TimeUnit.MINUTES);
        this.scheduler.scheduleAtFixedRate(new FlushLastSeenTask(this), 1L, 1L, TimeUnit.MINUTES);
        this.scheduler.scheduleAtFixedRate(new RefreshPlaylistsTask(this), 0L, 1L, TimeUnit.MINUTES);
        this.scheduler.scheduleAtFixedRate(new StopIdleStreamsTask(this), 1L, 1L, TimeUnit.SECONDS);

        LOGGER.info("Preparing webserver...");
        RoutingHandler routes = Handlers.routing()
                .get("/api/auth/login", new LoginHandler(this))
                .get("/api/auth/callback", new CallbackHandler(this))
                .post("/api/auth/logout", new LogoutHandler(this))
                .get("/api/me", new GetCurrentUserHandler(this))
                .get("/api/me/sessions", new ListSessionsHandler(this))
                .delete("/api/me/sessions", new SignOutOtherSessionsHandler(this))
                .delete("/api/me/sessions/{session}", new SignOutSessionHandler(this))
                .get("/api/me/api-keys", new ListOwnApiKeysHandler(this))
                .post("/api/me/api-keys", new CreateApiKeyHandler(this))
                .delete("/api/me/api-keys/{key}", new RevokeApiKeyHandler(this, false))
                .get("/api/playlists", new ListPlaylistsHandler(this))
                .post("/api/playlists", new CreatePlaylistHandler(this))
                .get("/api/playlists/{playlist}", new GetPlaylistHandler(this))
                .add(Methods.PATCH, "/api/playlists/{playlist}", new UpdatePlaylistHandler(this))
                .delete("/api/playlists/{playlist}", new DeletePlaylistHandler(this))
                .post("/api/playlists/{playlist}/refresh", new RefreshPlaylistHandler(this))
                .get("/api/playlists/{playlist}/epg-channels", new ListEpgChannelsHandler(this))
                .get("/api/channels", new ListChannelsHandler(this))
                .get("/api/channels/{channel}", new GetChannelHandler(this))
                .get("/api/channels/{channel}/logo", new GetChannelLogoHandler(this))
                .add(Methods.PATCH, "/api/channels/{channel}", new UpdateChannelHandler(this))
                .get("/api/guide", new GetGuideHandler(this))
                .get("/api/profiles", new ListProfilesHandler(this))
                .get("/api/streams", new ListStreamsHandler(this))
                .post("/api/streams", new StartStreamHandler(this))
                .delete("/api/streams/{stream}", new StopStreamHandler(this))
                .get("/api/users", new ListUsersHandler(this))
                .delete("/api/users/{user}/sessions", new SignOutUserHandler(this))
                .get("/api/api-keys", new ListApiKeysHandler(this))
                .delete("/api/api-keys/{key}", new RevokeApiKeyHandler(this, true))
                .get("/api/ui/{slot}", new ListSectionsHandler(this))
                .get("/api/plugins", new ListPluginsHandler(this))
                .post("/api/plugins", new UploadPluginHandler(this))
                .add(Methods.PATCH, "/api/plugins/{plugin}", new UpdatePluginHandler(this))
                .delete("/api/plugins/{plugin}", new DeletePluginHandler(this))
                .get("/api/plugins/{plugin}/icon", new GetPluginIconHandler(this))
                .get("/api/plugins/{plugin}/pages/{page}", new GetPluginPageHandler(this, UiRegistry.Area.ADMIN))
                .get("/api/plugins/{plugin}/pages/{page}/{subPage}", new GetPluginPageHandler(this, UiRegistry.Area.ADMIN))
                .get("/api/pages", new ListViewerPagesHandler(this))
                .get("/api/pages/{plugin}/{page}", new GetPluginPageHandler(this, UiRegistry.Area.VIEWER))
                .get("/api/pages/{plugin}/{page}/{subPage}", new GetPluginPageHandler(this, UiRegistry.Area.VIEWER))
                .get("/api/plugins/{plugin}/routes/*", new PluginRouteHandler(this))
                .post("/api/plugins/{plugin}/*", new SubmitFormHandler(this))
                .get("/live/{token}/{file}", new GetStreamFileHandler(this))
                .setFallbackHandler(this.fallbackHandler())
                .setInvalidMethodHandler((exchange) -> Responses.error(exchange, StatusCodes.METHOD_NOT_ALLOWED, "Method not allowed"));

        // Stream segments are compressed video already, gzipping them would only cost CPU
        ContentEncodingRepository encodings = new ContentEncodingRepository()
                .addEncodingHandler("gzip", new GzipEncodingProvider(), 50, Predicates.not(Predicates.prefix("/live/")));

        this.server = Undertow.builder()
                .addHttpListener(this.config.server().port(), this.config.server().host())
                // Every request is handled on a worker thread in blocking mode, so handlers can do database and network IO directly
                .setHandler(new BlockingHandler(new EncodingHandler(new ErrorHandler(routes), encodings)))
                .build();
        this.server.start();
        LOGGER.info("Kijkbuis is ready on {}", this.config.server().publicUrl());
    }

    /**
     * @return what handles requests the API doesn't: the frontend if it's served, otherwise a 404
     */
    @NotNull
    private HttpHandler fallbackHandler() {
        HttpHandler notFound = (exchange) -> Responses.error(exchange, StatusCodes.NOT_FOUND, "Not found");
        Path frontendDir = this.config.server().frontendDir();
        if (frontendDir == null) {
            LOGGER.info("Only serving the API, server.frontend-dir is not set");
            return notFound;
        }
        if (!Files.isRegularFile(frontendDir.resolve("index.html"))) {
            LOGGER.warn("Not serving the frontend, {} has no index.html. Check server.frontend-dir in the config.", frontendDir.toAbsolutePath());
            return notFound;
        }
        LOGGER.info("Serving the frontend from {}", frontendDir.toAbsolutePath());
        return new FrontendHandler(frontendDir);
    }

    void stop() {
        if (this.server != null) {
            this.server.stop();
        }
        if (this.scheduler != null) {
            this.scheduler.shutdownNow();
        }
        if (this.playlistManager != null) {
            this.playlistManager.close();
        }
        if (this.epgManager != null) {
            this.epgManager.close();
        }
        if (this.streamManager != null) {
            this.streamManager.close();
        }
        // After the streams stopped, so plugins hear about that
        if (this.pluginManager != null) {
            this.pluginManager.disableAll();
        }
        this.upstream.close();
        if (this.lastSeenTracker != null) {
            new FlushLastSeenTask(this).run();
        }
        this.database.close();
    }

    /**
     * @return Kijkbuis' version, such as 1.0.0-SNAPSHOT
     */
    @NotNull
    static String version() {
        return VERSION;
    }

    /**
     * @return the version of Kijkbuis, see gradle.properties
     */
    @NotNull
    private static String readVersion() {
        // Filled in by the build
        try (InputStream in = KijkbuisApp.class.getResourceAsStream("version.txt")) {
            return new String(Objects.requireNonNull(in, "version.txt is missing").readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @NotNull
    public KijkbuisConfig config() {
        return this.config;
    }

    @NotNull
    public Database database() {
        return this.database;
    }

    @NotNull
    public UserManager userManager() {
        return this.userManager;
    }

    @NotNull
    public LastSeenTracker lastSeenTracker() {
        return this.lastSeenTracker;
    }

    @NotNull
    public SessionManager sessionManager() {
        return this.sessionManager;
    }

    @NotNull
    public ApiKeyManager apiKeyManager() {
        return this.apiKeyManager;
    }

    @NotNull
    public OidcClient oidcClient() {
        return this.oidcClient;
    }

    @NotNull
    public LogoCache logoCache() {
        return this.logoCache;
    }

    @NotNull
    public ChannelManager channelManager() {
        return this.channelManager;
    }

    @NotNull
    public EpgManager epgManager() {
        return this.epgManager;
    }

    @NotNull
    public PlaylistManager playlistManager() {
        return this.playlistManager;
    }

    @NotNull
    public StreamManager streamManager() {
        return this.streamManager;
    }

    @NotNull
    public PluginManager pluginManager() {
        return this.pluginManager;
    }

    @NotNull
    public UiRegistry uiRegistry() {
        return this.uiRegistry;
    }

    @NotNull
    public RouteRegistry routeRegistry() {
        return this.routeRegistry;
    }

}
