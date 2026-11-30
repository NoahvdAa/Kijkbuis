package nl.noahvanderaa.kijkbuis.api.ui;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * A cell of a {@link Table} with a button that puts a channel on the viewer's TV, on the screen they picked in
 * multiview. See {@link ListItem#watch} for the same on a list.
 *
 * @param channelId the ID of the channel, such as {@code stream.channel().id()}
 */
public record WatchButton(@NotNull UUID channelId) {

    public WatchButton {
        Objects.requireNonNull(channelId, "channelId");
    }
}
