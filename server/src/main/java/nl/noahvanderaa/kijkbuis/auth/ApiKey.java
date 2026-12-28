package nl.noahvanderaa.kijkbuis.auth;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

/**
 * A key that lets a script do anything the user who made it can. This doesn't have the key itself, which is only shown
 * once, see {@link ApiKeyManager#create}.
 *
 * @param userId     the user it belongs to
 * @param name       what its owner calls it, to tell their keys apart
 * @param lastUsedAt when it was last used, which can be a minute behind, or null if it never was
 * @param expiresAt  when it stops working, or null if it doesn't
 */
public record ApiKey(@NotNull UUID id, @NotNull UUID userId, @NotNull String name, @NotNull Instant createdAt,
                     @Nullable Instant lastUsedAt, @Nullable Instant expiresAt) {

    @NotNull
    public JsonObject serialize() {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", this.id.toString());
        obj.addProperty("name", this.name);
        obj.addProperty("createdAt", this.createdAt.toString());
        obj.addProperty("lastUsedAt", this.lastUsedAt != null ? this.lastUsedAt.toString() : null);
        obj.addProperty("expiresAt", this.expiresAt != null ? this.expiresAt.toString() : null);
        return obj;
    }

}
