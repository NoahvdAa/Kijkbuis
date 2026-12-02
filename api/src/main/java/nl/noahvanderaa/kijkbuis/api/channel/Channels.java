package nl.noahvanderaa.kijkbuis.api.channel;

import nl.noahvanderaa.kijkbuis.api.user.User;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The channels of every playlist. A channel keeps its ID when its playlist is refreshed, but it's gone once the playlist
 * leaves it out or is removed, so an ID a plugin stored can stop finding its channel.
 */
public interface Channels {

    /**
     * @return the channel with this ID, or null if there's no such channel (anymore)
     * @throws IllegalStateException if the channels can't be read
     */
    @Nullable
    Channel find(@NotNull UUID id);

    /**
     * @return every channel, in the order of the channel list: by playlist, in the order they were added, then in the
     * order of the playlist
     * @throws IllegalStateException if the channels can't be read
     */
    @NotNull
    List<Channel> all();

    /**
     * Use this rather than {@link #all()} for what a user sees, such as a list of channels on a page for viewers. For
     * now, everyone can watch every channel, but that's where it would change.
     *
     * @return the channels the user can watch, in the order of the channel list
     * @throws IllegalStateException if the channels can't be read
     */
    @NotNull
    List<Channel> visibleTo(@NotNull User user);

}
