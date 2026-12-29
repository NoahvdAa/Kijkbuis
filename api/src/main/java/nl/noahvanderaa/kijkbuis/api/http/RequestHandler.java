package nl.noahvanderaa.kijkbuis.api.http;

import nl.noahvanderaa.kijkbuis.api.user.User;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Responds to the requests to one of the plugin's routes, see {@link HttpManager}. It's called on the thread of the
 * request, so it must be thread-safe.
 */
@FunctionalInterface
public interface RequestHandler {

    /**
     * Anyone who can log in can make requests, so check whether the user may see the response, such as with
     * {@link User#hasPrivilege}.
     *
     * @param user who's making the request. With an API key, that's its owner.
     * @return what to respond with, which is sent as JSON: a Map with text as its keys, an Iterable, a String, a Number,
     * a Boolean or null. The values in maps and iterables can be any of those too.
     * @throws RequestException to respond with an error, such as when a parameter is missing
     * @throws Exception        if something else went wrong, which is logged. Whoever made the request only hears that it failed.
     */
    @Nullable
    Object handle(@NotNull User user, @NotNull Request request) throws Exception;

}
