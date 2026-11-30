package nl.noahvanderaa.kijkbuis.plugin;

import nl.noahvanderaa.kijkbuis.api.plugin.PluginInfo;
import nl.noahvanderaa.kijkbuis.api.ui.FormHandler;
import nl.noahvanderaa.kijkbuis.api.ui.PageProvider;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiRegistryTest {

    private static final PluginInfo PLUGIN = new PluginInfo("plugin", "Plugin", "1.0.0", "Plugin", "0.0", null, null);
    private static final PluginInfo OTHER_PLUGIN = new PluginInfo("other", "Other plugin", "1.0.0", "Other", "0.0", null, null);
    private static final FormHandler HANDLER = (viewer, values) -> {
    };

    private static final PageProvider PAGE = (viewer, filters) -> List.of();
    private static final User KID = new User(UUID.randomUUID(), "kid", "Kid", Set.of("kids"), Set.of());
    private static final User GROWN_UP = new User(UUID.randomUUID(), "grown-up", "Grown-up", Set.of(), Set.of());

    private final UiRegistry registry = new UiRegistry();

    @Test
    void subPagesBelongToTheirPage() {
        this.registry.registerPage(PLUGIN, UiRegistry.Area.ADMIN, null, "playback", "Playback", PAGE);
        this.registry.registerPage(PLUGIN, UiRegistry.Area.ADMIN, null, "users", "Users", PAGE);
        this.registry.registerPage(PLUGIN, UiRegistry.Area.ADMIN, "playback", "users", "Users", PAGE);

        assertEquals(List.of("playback", "users"), this.ids(UiRegistry.Area.ADMIN, null), "Sub-pages aren't pages of their own");
        assertEquals(List.of("users"), this.ids(UiRegistry.Area.ADMIN, "playback"));
        assertNotNull(this.registry.page(UiRegistry.Area.ADMIN, "plugin", "playback", "users"));
        assertNull(this.registry.page(UiRegistry.Area.ADMIN, "plugin", "users", "users"));
        assertThrows(IllegalArgumentException.class, () -> this.registry.registerPage(PLUGIN, UiRegistry.Area.ADMIN, "playback", "users", "Users", PAGE),
                "One per page");
        assertThrows(IllegalArgumentException.class, () -> this.registry.registerPage(PLUGIN, UiRegistry.Area.ADMIN, "playback", "Not valid", "Users", PAGE));

        this.registry.unregisterAll(PLUGIN);
        assertEquals(List.of(), this.ids(UiRegistry.Area.ADMIN, "playback"));
    }

    @Test
    void pagesForViewersHaveIdsOfTheirOwn() {
        this.registry.registerPage(PLUGIN, UiRegistry.Area.ADMIN, null, "playback", "Playback", PAGE);
        this.registry.registerPage(PLUGIN, UiRegistry.Area.VIEWER, null, "playback", "Playback", PAGE);

        assertEquals(List.of("playback"), this.ids(UiRegistry.Area.ADMIN, null));
        assertEquals(List.of("playback"), this.ids(UiRegistry.Area.VIEWER, null));
        assertThrows(IllegalArgumentException.class, () -> this.registry.registerPage(PLUGIN, UiRegistry.Area.VIEWER, null, "playback", "Again", PAGE));
    }

    @Test
    void pluginsSayWhoMaySeeTheirPagesForViewers() {
        this.registry.registerPage(PLUGIN, UiRegistry.Area.VIEWER, null, "tonight", "Tonight", PAGE);
        this.registry.registerPage(PLUGIN, UiRegistry.Area.VIEWER, null, "kids", "Kids", PAGE);
        this.registry.registerPage(PLUGIN, UiRegistry.Area.VIEWER, "kids", "cartoons", "Cartoons", PAGE);
        // Said after the sub-page, which still follows it
        this.registry.visibleTo(PLUGIN, "kids", (user) -> user.groups().contains("kids"));
        this.registry.registerPage(OTHER_PLUGIN, UiRegistry.Area.VIEWER, null, "broken", "Broken", PAGE);
        this.registry.visibleTo(OTHER_PLUGIN, "broken", (user) -> {
            throw new IllegalStateException("Broken on purpose");
        });

        assertEquals(List.of("tonight", "kids"), this.registry.viewerPages(KID).stream().map(UiRegistry.RegisteredPage::id).toList());
        assertEquals(List.of("tonight"), this.registry.viewerPages(GROWN_UP).stream().map(UiRegistry.RegisteredPage::id).toList(),
                "Pages that fail to say are hidden");
        UiRegistry.RegisteredPage cartoons = this.registry.page(UiRegistry.Area.VIEWER, "plugin", "kids", "cartoons");
        assertNotNull(cartoons);
        assertTrue(this.registry.canSee(cartoons, KID));
        assertFalse(this.registry.canSee(cartoons, GROWN_UP), "Sub-pages follow their page");
    }

    @NotNull
    private List<String> ids(@NotNull UiRegistry.Area area, @Nullable String parent) {
        return this.registry.pages(area, "plugin", parent).stream().map(UiRegistry.RegisteredPage::id).toList();
    }

    @Test
    void formsAreHandledPerPluginAndAction() {
        this.registry.handleForm(PLUGIN, "settings", HANDLER);
        this.registry.handleForm(OTHER_PLUGIN, "settings", HANDLER);

        assertNotNull(this.registry.form("plugin", "settings"));
        assertNull(this.registry.form("plugin", "other"));
        assertThrows(IllegalArgumentException.class, () -> this.registry.handleForm(PLUGIN, "settings", HANDLER), "One handler per action");

        this.registry.unregisterAll(PLUGIN);
        assertNull(this.registry.form("plugin", "settings"));
        assertNotNull(this.registry.form("other", "settings"));
    }

    @Test
    void onlyHandlesActionsFormsCanHave() {
        assertThrows(IllegalArgumentException.class, () -> this.registry.handleForm(PLUGIN, "/settings", HANDLER));
        assertThrows(IllegalArgumentException.class, () -> this.registry.handleForm(PLUGIN, "../settings", HANDLER));
    }

}
