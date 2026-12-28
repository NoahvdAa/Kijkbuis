package nl.noahvanderaa.kijkbuis.user;

import com.google.gson.JsonObject;
import nl.noahvanderaa.kijkbuis.net.KBSerializable;
import org.jetbrains.annotations.NotNull;

import java.time.Instant;

/**
 * A user as admins see them in the list of users.
 *
 * @param user         the user
 * @param createdAt    when they first logged in
 * @param lastSeenAt   when they last used Kijkbuis
 * @param sessionCount how many browsers they're logged in on
 * @param apiKeyCount  how many API keys they have that still work
 */
public record UserDetails(@NotNull User user, @NotNull Instant createdAt, @NotNull Instant lastSeenAt,
                          int sessionCount, int apiKeyCount) implements KBSerializable {

    @Override
    @NotNull
    public JsonObject serialize(@NotNull User user) {
        JsonObject obj = this.user.serialize(user);

        obj.addProperty("createdAt", this.createdAt.toString());
        obj.addProperty("lastSeenAt", this.lastSeenAt.toString());
        obj.addProperty("sessionCount", this.sessionCount);
        obj.addProperty("apiKeyCount", this.apiKeyCount);

        return obj;
    }

}
