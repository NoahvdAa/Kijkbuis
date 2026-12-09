package nl.noahvanderaa.kijkbuis.auth;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;

/**
 * A login session, as users see it in their list of sessions.
 *
 * @param id         what identifies the session without being its token, see {@link SessionManager#idOf}
 * @param createdAt  when the user logged in
 * @param lastSeenAt when the session was last used, including for watching
 * @param expiresAt  when the user has to log in again
 * @param userAgent  the user agent of the browser that logged in, or null for sessions from before Kijkbuis kept it
 */
public record Session(@NotNull String id, @NotNull Instant createdAt, @NotNull Instant lastSeenAt,
                      @NotNull Instant expiresAt, @Nullable String userAgent) {

    @NotNull
    public Device device() {
        return Device.fromUserAgent(this.userAgent);
    }

}
