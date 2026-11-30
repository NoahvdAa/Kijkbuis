package nl.noahvanderaa.kijkbuis.api.ui;

import nl.noahvanderaa.kijkbuis.api.user.User;
import org.jetbrains.annotations.NotNull;

import java.util.function.Predicate;

/**
 * A page a plugin added next to the channels and the guide, see {@link UiManager#registerViewerPage}.
 */
public interface ViewerPage {

    /**
     * Only shows the page to some users, such as the ones in a group. Everyone else doesn't get a link to it, and can't
     * open it or its sub-pages. Without this, everyone who's logged in can.
     *
     * @param who says whether a user may see the page. It's asked every time someone loads the menus or opens the page,
     *            on the thread of the request, so it must be thread-safe and quick. If it throws, the error is logged
     *            and the user doesn't see the page.
     * @return this page, to add sub-pages
     */
    @NotNull
    ViewerPage visibleTo(@NotNull Predicate<User> who);

    /**
     * Adds a sub-page to this page, such as one for each day. It's shown as a tab on this page, next to a tab for this
     * page itself. Sub-pages can't have sub-pages of their own.
     *
     * @param id    the sub-page's ID within this page, which ends up in its URL: lowercase letters, digits and dashes
     * @param title the name of the sub-page on its tab
     * @return this page, to add more sub-pages
     * @throws IllegalArgumentException if the ID isn't valid, or this page already has a sub-page with it
     */
    @NotNull
    ViewerPage subPage(@NotNull String id, @NotNull String title, @NotNull PageProvider provider);
}
