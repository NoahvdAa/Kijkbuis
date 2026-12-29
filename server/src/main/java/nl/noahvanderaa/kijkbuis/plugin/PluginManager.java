package nl.noahvanderaa.kijkbuis.plugin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import me.noahvdaa.schemashift.SchemaShift;
import nl.noahvanderaa.kijkbuis.api.channel.Channels;
import nl.noahvanderaa.kijkbuis.api.epg.Guide;
import nl.noahvanderaa.kijkbuis.api.plugin.KijkbuisPlugin;
import nl.noahvanderaa.kijkbuis.api.plugin.PluginInfo;
import nl.noahvanderaa.kijkbuis.api.user.Users;
import nl.noahvanderaa.kijkbuis.channel.LogoCache;
import nl.noahvanderaa.kijkbuis.database.ScriptMigration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds plugins, and starts the ones that are on. A plugin is a jar with a kijkbuis-plugin.json in it, which has the
 * fields of {@link PluginInfo}.
 * <ul>
 *     <li>Built-in plugins come with Kijkbuis, in a directory of their own. They're on unless an admin turns them off,
 *     and can't be deleted.</li>
 *     <li>Other plugins are in the plugins directory next to the config, where admins put or upload them. They're off
 *     until an admin turns them on.</li>
 * </ul>
 * Turning plugins on or off, and adding or deleting them, takes effect when Kijkbuis starts again. Jars that aren't
 * plugins Kijkbuis can load are skipped, so Kijkbuis still starts.
 * <p>
 * Every plugin, built in or not, gets a directory of its own in the plugins directory, named after its ID, which holds
 * its database.
 */
public class PluginManager {

    public static final String INFO_FILE = "kijkbuis-plugin.json";
    /**
     * The largest jar admins can upload
     */
    public static final int MAX_UPLOAD_BYTES = 50 * 1024 * 1024;
    private static final int MAX_ICON_BYTES = 1024 * 1024;
    private static final String MIGRATIONS_DIRECTORY = "migrations/";
    private static final Logger LOGGER = LogManager.getLogger(PluginManager.class);
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_]{0,31}");
    /**
     * A version's major and minor number, followed by anything such as a patch number or -SNAPSHOT
     */
    private static final Pattern VERSION = Pattern.compile("(\\d{1,9})\\.(\\d{1,9})(?:[.-].*)?");

    @Nullable
    private final Path builtInDirectory;
    private final Path directory;
    private final String kijkbuisVersion;
    private final boolean safeMode;
    private final PluginStates states;
    private final EventBus eventBus;
    private final UiRegistry ui;
    private final RouteRegistry routes;
    private final Guide guide;
    private final Channels channels;
    private final Users users;
    /**
     * Decides when plugins' tasks are due, see {@link PluginScheduler}
     */
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().name("plugin-timer").daemon().factory());
    /**
     * The enabled plugins, in the order they were enabled
     */
    private final List<LoadedPlugin> plugins = new ArrayList<>();
    /**
     * Why plugins that were on didn't start, by ID
     */
    private final Map<String, String> startupProblems = new HashMap<>();

    /**
     * @param builtInDirectory the directory with the plugins that come with Kijkbuis, or null if there's none, such as
     *                         when Kijkbuis isn't run from an installation
     * @param directory        the plugins directory, with the plugins admins added and every plugin's data
     * @param safeMode         whether to start without any plugins, such as when one keeps Kijkbuis from working
     */
    public PluginManager(@Nullable Path builtInDirectory, @NotNull Path directory, @NotNull String kijkbuisVersion, boolean safeMode,
                         @NotNull PluginStates states, @NotNull EventBus eventBus, @NotNull UiRegistry ui, @NotNull RouteRegistry routes,
                         @NotNull Guide guide, @NotNull Channels channels, @NotNull Users users) {
        this.builtInDirectory = builtInDirectory;
        this.directory = directory;
        this.kijkbuisVersion = kijkbuisVersion;
        this.safeMode = safeMode;
        this.states = states;
        this.eventBus = eventBus;
        this.ui = ui;
        this.routes = routes;
        this.guide = guide;
        this.channels = channels;
        this.users = users;
        // Cancelled tasks would otherwise stay in the timer's queue until they would have been due
        this.timer.setRemoveOnCancelPolicy(true);
    }

    /**
     * Starts the plugins that are on: the built-in ones first, then the others, each in alphabetical order of their
     * jars. Creates the plugins directory if it doesn't exist yet, so it's clear where plugins go.
     */
    public synchronized void enableAll() throws IOException, SQLException {
        Files.createDirectories(this.directory);
        List<FoundPlugin> found = this.discover();
        for (FoundPlugin plugin : found) {
            if (plugin.problem() != null) {
                LOGGER.error("Skipping plugin {}: {}", plugin.jar().getFileName(), plugin.problem());
            }
        }
        if (this.safeMode) {
            LOGGER.warn("Starting in safe mode, so no plugins are started");
            return;
        }
        Map<String, Boolean> states = this.states.all();
        for (FoundPlugin plugin : found) {
            if (plugin.problem() == null && isOn(plugin, states)) {
                this.enable(plugin);
            }
        }
    }

    /**
     * Disables every plugin, the last one enabled first, when Kijkbuis stops.
     */
    public synchronized void disableAll() {
        for (LoadedPlugin plugin : this.plugins.reversed()) {
            // First, so onDisable doesn't have to worry about tasks that are still running
            plugin.cancelTasks();
            try {
                plugin.instance().onDisable();
            } catch (Exception | LinkageError ex) {
                LOGGER.error("{} failed to disable", plugin.info().name(), ex);
            }
            this.eventBus.unregisterAll(plugin.info());
            this.ui.unregisterAll(plugin.info());
            this.routes.unregisterAll(plugin.info());
            plugin.close();
            LOGGER.info("Disabled {}", plugin.info().name());
        }
        this.plugins.clear();
        this.timer.shutdownNow();
    }

    /**
     * @return the enabled plugins, in the order they were enabled
     */
    @NotNull
    public synchronized List<LoadedPlugin> plugins() {
        return List.copyOf(this.plugins);
    }

    /**
     * @return the enabled plugin with the ID, or null if there's none
     */
    @Nullable
    public synchronized LoadedPlugin find(@NotNull String id) {
        return this.plugins.stream().filter((plugin) -> plugin.info().id().equals(id)).findFirst().orElse(null);
    }

    /**
     * @return whether Kijkbuis started without any plugins
     */
    public boolean safeMode() {
        return this.safeMode;
    }

    /**
     * Finds the plugins as they are now, which are the ones that start when Kijkbuis starts again, if they're on: the
     * built-in ones first, then the others, each in alphabetical order of their jars.
     */
    @NotNull
    public List<FoundPlugin> discover() throws IOException {
        List<FoundPlugin> found = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        if (this.builtInDirectory != null) {
            for (Path jar : jars(this.builtInDirectory)) {
                found.add(this.inspect(jar, true, ids));
            }
        }
        for (Path jar : jars(this.directory)) {
            found.add(this.inspect(jar, false, ids));
        }
        return found;
    }

    /**
     * @return every plugin there is now, and every one that's running, with what happens to it when Kijkbuis starts
     * again
     */
    @NotNull
    public synchronized List<PluginStatus> overview() throws IOException, SQLException {
        Map<String, Boolean> states = this.states.all();
        List<PluginStatus> statuses = new ArrayList<>();
        Set<String> listed = new HashSet<>();
        for (FoundPlugin plugin : this.discover()) {
            LoadedPlugin loaded = plugin.id() != null ? this.find(plugin.id()) : null;
            String problem = plugin.problem();
            if (problem == null && loaded == null && plugin.id() != null && isOn(plugin, states)) {
                problem = this.startupProblems.get(plugin.id());
            }
            LoadedPlugin.Icon icon = loaded != null ? loaded.icon() : plugin.info() != null ? readIcon(plugin.jar(), plugin.info(), false) : null;
            statuses.add(new PluginStatus(loaded != null ? loaded.info() : plugin.info(), plugin.id(), plugin.jar().getFileName().toString(),
                    plugin.builtIn(), loaded, plugin.id() != null && isOn(plugin, states), problem, icon));
            if (plugin.id() != null) {
                listed.add(plugin.id());
            }
        }
        // Deleted, but running until Kijkbuis stops
        for (LoadedPlugin loaded : this.plugins) {
            if (!listed.contains(loaded.info().id())) {
                statuses.add(new PluginStatus(loaded.info(), loaded.info().id(), null, false, loaded, false, null, loaded.icon()));
            }
        }
        return statuses;
    }

    /**
     * Turns a plugin on or off for when Kijkbuis starts again.
     *
     * @return false if there's no plugin with the ID
     */
    public synchronized boolean setOn(@NotNull String id, boolean on) throws IOException, SQLException {
        if (this.discover().stream().noneMatch((plugin) -> id.equals(plugin.id()))) {
            return false;
        }
        this.states.set(id, on);
        return true;
    }

    /**
     * Saves an uploaded plugin in the plugins directory. Like any plugin there, it starts when Kijkbuis starts again, if
     * it's on. One with the ID of a plugin that's there already replaces it, and stays on or off.
     *
     * @return the ID of the plugin
     * @throws IllegalArgumentException if it's not a plugin Kijkbuis can load, or it has the ID of a built-in plugin.
     *                                  The message says why.
     */
    @NotNull
    public synchronized String upload(byte @NotNull [] data) throws IOException {
        Files.createDirectories(this.directory);
        // Not a jar, so it's never found as a plugin while it's checked
        Path upload = Files.createTempFile(this.directory, ".upload-", ".tmp");
        try {
            Files.write(upload, data);
            PluginInfo info;
            try {
                info = parseInfo(upload);
                String problem = this.problemWith(info);
                if (problem != null) {
                    throw new InvalidPluginException(problem);
                }
                if (!hasClass(upload, info.main())) {
                    throw new InvalidPluginException("its main class " + info.main() + " isn't in it");
                }
            } catch (InvalidPluginException ex) {
                throw new IllegalArgumentException("That's not a plugin Kijkbuis can load: " + ex.getMessage());
            }
            List<FoundPlugin> found = this.discover();
            if (found.stream().anyMatch((plugin) -> plugin.builtIn() && plugin.info() != null && plugin.info().id().equals(info.id()))) {
                throw new IllegalArgumentException(info.name() + " comes with Kijkbuis, so it can't be uploaded");
            }
            Path jar = this.directory.resolve(info.id() + ".jar");
            Files.move(upload, jar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            // Other jars of the plugin, such as an older version under another name, would take its ID
            for (FoundPlugin plugin : found) {
                if (!plugin.builtIn() && plugin.info() != null && plugin.info().id().equals(info.id()) && !plugin.jar().equals(jar)) {
                    Files.deleteIfExists(plugin.jar());
                }
            }
            return info.id();
        } finally {
            Files.deleteIfExists(upload);
        }
    }

    /**
     * Deletes a plugin from the plugins directory, along with what admins chose for it. If it's running, it keeps
     * running until Kijkbuis stops.
     *
     * @param data whether to delete its data too, which can only be done when it isn't running
     * @return false if there's no plugin with the ID
     * @throws IllegalStateException if it's built in, or its data should go while it's running. The message says why.
     */
    public synchronized boolean delete(@NotNull String id, boolean data) throws IOException, SQLException {
        List<FoundPlugin> jars = this.discover().stream().filter((plugin) -> plugin.info() != null && plugin.info().id().equals(id)).toList();
        if (jars.isEmpty() || !ID.matcher(id).matches()) {
            return false;
        }
        if (jars.stream().anyMatch(FoundPlugin::builtIn)) {
            throw new IllegalStateException(jars.getFirst().info().name() + " comes with Kijkbuis, so it can only be turned off");
        }
        if (data && this.find(id) != null) {
            throw new IllegalStateException(jars.getFirst().info().name() + " is running, so its data can only be deleted once it's off and Kijkbuis "
                    + "restarted");
        }
        for (FoundPlugin plugin : jars) {
            Files.deleteIfExists(plugin.jar());
        }
        this.states.forget(id);
        Path dataDirectory = this.directory.resolve(id);
        if (data && Files.isDirectory(dataDirectory)) {
            try (Stream<Path> files = Files.walk(dataDirectory)) {
                // Deepest first, so directories are empty when they're deleted
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(file);
                }
            }
        }
        return true;
    }

    /**
     * @return the jars in a directory, in alphabetical order, or none if it doesn't exist
     */
    @NotNull
    private static List<Path> jars(@NotNull Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter((file) -> file.getFileName().toString().endsWith(".jar") && Files.isRegularFile(file)).sorted().toList();
        }
    }

    /**
     * @param ids the IDs of the plugins found before this one, which this one's ID is added to
     */
    @NotNull
    private FoundPlugin inspect(@NotNull Path jar, boolean builtIn, @NotNull Set<String> ids) {
        PluginInfo info;
        try {
            info = parseInfo(jar);
        } catch (InvalidPluginException ex) {
            return new FoundPlugin(jar, builtIn, null, null, ex.getMessage());
        }
        if (!ID.matcher(info.id()).matches()) {
            return new FoundPlugin(jar, builtIn, info, null, invalidId(info.id()));
        }
        if (!ids.add(info.id())) {
            return new FoundPlugin(jar, builtIn, info, null, "a plugin with ID " + info.id() + " is there already");
        }
        return new FoundPlugin(jar, builtIn, info, info.id(), this.problemWith(info));
    }

    private static boolean isOn(@NotNull FoundPlugin plugin, @NotNull Map<String, Boolean> states) {
        return Objects.requireNonNullElse(states.get(plugin.id()), plugin.builtIn());
    }

    private void enable(@NotNull FoundPlugin found) {
        PluginInfo info = Objects.requireNonNull(found.info());
        Path jar = found.jar();
        PluginClassLoader classLoader = null;
        LoadedPlugin plugin = null;
        try {
            classLoader = new PluginClassLoader(info.id(), jar);
            KijkbuisPlugin instance = instantiate(info, classLoader);
            plugin = new LoadedPlugin(info, readIcon(jar, info, true), classLoader, instance, this.directory.resolve(info.id()), this.eventBus, this.ui,
                    this.routes, this.guide, this.channels, this.users, this.timer);
            migrate(plugin, jar);
            instance.onEnable(plugin);
            this.plugins.add(plugin);
            LOGGER.info("Enabled {} {}", info.name(), info.version());
        } catch (InvalidPluginException ex) {
            LOGGER.error("Skipping plugin {}: {}", jar.getFileName(), ex.getMessage());
            this.startupProblems.put(info.id(), ex.getMessage());
            close(plugin, classLoader);
        } catch (Exception | LinkageError ex) {
            LOGGER.error("Failed to enable {} {}", info.name(), info.version(), ex);
            this.startupProblems.put(info.id(), "it failed to start: " + ex);
            this.eventBus.unregisterAll(info);
            this.ui.unregisterAll(info);
            this.routes.unregisterAll(info);
            close(plugin, classLoader);
        }
    }

    /**
     * Runs the migrations in the plugin's jar that didn't run on its database yet: the SQL scripts in its migrations
     * directory, in alphabetical order. They run in one transaction, so if one fails, none of them happened.
     */
    private static void migrate(@NotNull LoadedPlugin plugin, @NotNull Path jar) throws IOException, SQLException {
        List<ScriptMigration> migrations = new ArrayList<>();
        try (JarFile file = new JarFile(jar.toFile())) {
            for (JarEntry entry : Collections.list(file.entries())) {
                String name = entry.getName();
                if (name.startsWith(MIGRATIONS_DIRECTORY) && name.endsWith(".sql") && name.indexOf('/', MIGRATIONS_DIRECTORY.length()) == -1) {
                    try (InputStream in = file.getInputStream(entry)) {
                        migrations.add(new ScriptMigration(name.substring(MIGRATIONS_DIRECTORY.length()), new String(in.readAllBytes(), StandardCharsets.UTF_8)));
                    }
                }
            }
        }
        if (migrations.isEmpty()) {
            return;
        }
        // The migration library only runs migrations that come after the last one it ran, in the order they're registered
        migrations.sort(Comparator.comparing(ScriptMigration::id));

        try (Connection connection = plugin.database().getConnection()) {
            SchemaShift migrator = SchemaShift.with(connection);
            migrator.registerMigrations(List.copyOf(migrations));
            connection.setAutoCommit(false);
            boolean applied;
            try {
                applied = migrator.migrateLatest();
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            }
            if (applied) {
                LOGGER.info("Applied the migrations of {}", plugin.info().name());
            }
        }
    }

    /**
     * Reads what a jar's kijkbuis-plugin.json says, without checking whether Kijkbuis can load it.
     */
    @NotNull
    private static PluginInfo parseInfo(@NotNull Path jar) throws InvalidPluginException {
        JsonObject json;
        try (JarFile file = new JarFile(jar.toFile())) {
            JarEntry entry = file.getJarEntry(INFO_FILE);
            if (entry == null) {
                throw new InvalidPluginException("it has no " + INFO_FILE);
            }
            try (Reader reader = new InputStreamReader(file.getInputStream(entry), StandardCharsets.UTF_8)) {
                json = JsonParser.parseReader(reader).getAsJsonObject();
            }
        } catch (IOException ex) {
            throw new InvalidPluginException("it can't be read: " + ex.getMessage());
        } catch (JsonParseException | IllegalStateException ex) {
            throw new InvalidPluginException("its " + INFO_FILE + " isn't a JSON object");
        }
        return new PluginInfo(string(json, "id"), string(json, "name"), string(json, "version"), string(json, "main"), string(json, "apiVersion"),
                optionalString(json, "description"), optionalString(json, "icon"));
    }

    /**
     * @return why Kijkbuis can't load a plugin, such as that it's made for another version, or null if it can
     */
    @Nullable
    private String problemWith(@NotNull PluginInfo info) {
        if (!ID.matcher(info.id()).matches()) {
            return invalidId(info.id());
        }
        if (!VERSION.matcher(info.apiVersion()).matches()) {
            return "its apiVersion must be a Kijkbuis version such as 1.2, rather than " + info.apiVersion();
        }
        if (!supports(this.kijkbuisVersion, info.apiVersion())) {
            return "it's made for Kijkbuis " + info.apiVersion() + ", this is Kijkbuis " + this.kijkbuisVersion;
        }
        return null;
    }

    @NotNull
    private static String invalidId(@NotNull String id) {
        return "its ID must be lowercase letters, digits and underscores, starting with a letter, rather than " + id;
    }

    /**
     * @return whether the jar has the compiled class with the name
     */
    private static boolean hasClass(@NotNull Path jar, @NotNull String className) throws InvalidPluginException {
        try (JarFile file = new JarFile(jar.toFile())) {
            return file.getJarEntry(className.replace('.', '/') + ".class") != null;
        } catch (IOException ex) {
            throw new InvalidPluginException("it can't be read: " + ex.getMessage());
        }
    }

    /**
     * @return whether a plugin made for one Kijkbuis version runs on another. That takes the same major version, and
     * the same minor version or a newer one, since only major versions change the API in ways that break plugins.
     */
    static boolean supports(@NotNull String kijkbuisVersion, @NotNull String apiVersion) {
        Matcher kijkbuis = VERSION.matcher(kijkbuisVersion);
        Matcher api = VERSION.matcher(apiVersion);
        if (!kijkbuis.matches() || !api.matches()) {
            return false;
        }
        return Integer.parseInt(kijkbuis.group(1)) == Integer.parseInt(api.group(1))
                && Integer.parseInt(kijkbuis.group(2)) >= Integer.parseInt(api.group(2));
    }

    @NotNull
    private static KijkbuisPlugin instantiate(@NotNull PluginInfo info, @NotNull ClassLoader classLoader) throws Exception {
        Class<?> main;
        try {
            main = Class.forName(info.main(), true, classLoader);
        } catch (ClassNotFoundException ex) {
            throw new InvalidPluginException("its main class " + info.main() + " doesn't exist");
        }
        if (!KijkbuisPlugin.class.isAssignableFrom(main)) {
            throw new InvalidPluginException("its main class " + info.main() + " doesn't implement KijkbuisPlugin");
        }

        try {
            return main.asSubclass(KijkbuisPlugin.class).getConstructor().newInstance();
        } catch (NoSuchMethodException ex) {
            throw new InvalidPluginException("its main class " + info.main() + " has no public constructor without parameters");
        }
    }

    @NotNull
    private static String string(@NotNull JsonObject json, @NotNull String key) throws InvalidPluginException {
        String value = optionalString(json, key);
        if (value == null) {
            throw new InvalidPluginException("its " + INFO_FILE + " has no " + key);
        }
        return value;
    }

    /**
     * @return the text under the key, or null if there's none
     * @throws InvalidPluginException if there's something other than text under the key
     */
    @Nullable
    private static String optionalString(@NotNull JsonObject json, @NotNull String key) throws InvalidPluginException {
        JsonElement value = json.get(key);
        if (value == null || value.isJsonNull()) {
            return null;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new InvalidPluginException("the " + key + " in its " + INFO_FILE + " must be text");
        }
        return value.getAsString().isBlank() ? null : value.getAsString();
    }

    /**
     * Reads the plugin's icon from its jar. A plugin with an icon that can't be used still works, so that's only
     * logged.
     *
     * @param log whether to log why the icon can't be used, which is done once when the plugin starts
     * @return the icon, or null if the plugin has none or it can't be used
     */
    @Nullable
    static LoadedPlugin.Icon readIcon(@NotNull Path jar, @NotNull PluginInfo info, boolean log) {
        if (info.icon() == null) {
            return null;
        }
        try (JarFile file = new JarFile(jar.toFile())) {
            JarEntry entry = file.getJarEntry(info.icon().startsWith("/") ? info.icon().substring(1) : info.icon());
            if (entry == null || entry.isDirectory()) {
                if (log) {
                    LOGGER.warn("{} has no icon at {} in its jar, showing it without one", info.name(), info.icon());
                }
                return null;
            }
            byte[] data;
            try (InputStream in = file.getInputStream(entry)) {
                data = in.readNBytes(MAX_ICON_BYTES + 1);
            }
            if (data.length > MAX_ICON_BYTES) {
                if (log) {
                    LOGGER.warn("The icon of {} is larger than 1 MB, showing it without one", info.name());
                }
                return null;
            }
            String contentType = LogoCache.imageType(null, data);
            if (contentType == null) {
                if (log) {
                    LOGGER.warn("The icon of {} isn't an image, showing it without one", info.name());
                }
                return null;
            }
            return new LoadedPlugin.Icon(contentType, data);
        } catch (IOException ex) {
            if (log) {
                LOGGER.warn("Failed to read the icon of {}, showing it without one", info.name(), ex);
            }
            return null;
        }
    }

    /**
     * Closes what was opened for a plugin that failed to enable.
     */
    private static void close(@Nullable LoadedPlugin plugin, @Nullable PluginClassLoader classLoader) {
        if (plugin != null) {
            plugin.close();
        } else if (classLoader != null) {
            try {
                classLoader.close();
            } catch (IOException ex) {
                LOGGER.warn("Failed to close the class loader of {}", classLoader.getName(), ex);
            }
        }
    }

    /**
     * Thrown when a jar isn't a plugin Kijkbuis can load. The message says why, after "Skipping plugin x.jar: ".
     */
    private static final class InvalidPluginException extends Exception {

        InvalidPluginException(@NotNull String message) {
            super(message);
        }

    }


    /**
     * A jar in the built-in directory or the plugins directory.
     *
     * @param info    what its kijkbuis-plugin.json says, or null if that can't be read
     * @param id      the ID it's turned on or off by, or null if it can't be, such as when another jar has its ID
     * @param problem why Kijkbuis can't load it, or null if it can
     */
    public record FoundPlugin(@NotNull Path jar, boolean builtIn, @Nullable PluginInfo info, @Nullable String id, @Nullable String problem) {
    }

    /**
     * A plugin as admins see it.
     *
     * @param info    what its kijkbuis-plugin.json says, or null if that can't be read
     * @param id      the ID it's turned on or off by, or null if it can't be
     * @param file    the name of its jar, or null if it was deleted while it's running
     * @param loaded  the plugin if it's running, or null if it isn't
     * @param on      whether it starts when Kijkbuis starts again
     * @param problem why it can't start, or didn't when Kijkbuis started, or null if nothing's wrong
     */
    public record PluginStatus(@Nullable PluginInfo info, @Nullable String id, @Nullable String file, boolean builtIn, @Nullable LoadedPlugin loaded,
                               boolean on, @Nullable String problem, @Nullable LoadedPlugin.Icon icon) {

        public boolean running() {
            return this.loaded != null;
        }

        /**
         * @return whether it was deleted while it's running, so it stops when Kijkbuis does
         */
        public boolean removed() {
            return this.file == null;
        }

    }

}
