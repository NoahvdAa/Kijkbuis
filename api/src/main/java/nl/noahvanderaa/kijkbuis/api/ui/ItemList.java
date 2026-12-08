package nl.noahvanderaa.kijkbuis.api.ui;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A list of items, such as the programmes someone watched.
 */
public final class ItemList implements Component {

    private final List<ListItem> items = new ArrayList<>();
    private String emptyText = null;
    private Layout layout = Layout.ROWS;

    /**
     * Adds an item to the end of the list.
     */
    @NotNull
    public ItemList add(@NotNull ListItem item) {
        this.items.add(item);
        return this;
    }

    /**
     * @param emptyText what to show when the list has no items, such as "You haven't watched anything yet", rather
     *                  than a general message
     */
    @NotNull
    public ItemList emptyText(@Nullable String emptyText) {
        this.emptyText = emptyText;
        return this;
    }

    /**
     * @param layout how the list shows its items, which is {@link Layout#ROWS} unless it's set
     */
    @NotNull
    public ItemList layout(@NotNull Layout layout) {
        this.layout = Objects.requireNonNull(layout, "layout");
        return this;
    }

    @NotNull
    public List<ListItem> items() {
        return List.copyOf(this.items);
    }

    @Nullable
    public String emptyText() {
        return this.emptyText;
    }

    @NotNull
    public Layout layout() {
        return this.layout;
    }

    /**
     * How a list shows its items.
     */
    public enum Layout {
        /**
         * Below each other, with the image as a thumbnail in front. Suits long lists, such as a history.
         */
        ROWS,
        /**
         * Side by side as cards, with the image on top, which viewers scroll through sideways. Suits a handful of
         * things to pick from, such as what's on now, especially with images and descriptions.
         */
        CAROUSEL
    }

}
