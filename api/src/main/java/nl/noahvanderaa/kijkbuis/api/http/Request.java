package nl.noahvanderaa.kijkbuis.api.http;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A request to one of the plugin's routes, see {@link HttpManager}.
 */
public interface Request {

    /**
     * @return the value of a parameter in the URL's query, or null if it's not there. The first one if it's there
     * several times.
     */
    @Nullable
    String query(@NotNull String name);

}
