package nl.noahvanderaa.kijkbuis.http.handler.apikey;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.http.Requests;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Revokes an API key, which stops working right away: one of the user's own, or for admins, anyone's.
 */
public class RevokeApiKeyHandler extends AuthenticatedHandler {

    private static final Logger LOGGER = LogManager.getLogger(RevokeApiKeyHandler.class);
    private final boolean anyone;

    /**
     * @param anyone whether it can be someone else's key, which takes the admin privilege
     */
    public RevokeApiKeyHandler(@NotNull KijkbuisApp app, boolean anyone) {
        super(app, anyone ? Privilege.ADMIN : null);
        this.anyone = anyone;
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        UUID id = Requests.pathUuid(exchange, "key", "API key not found");
        if (!this.app.apiKeyManager().revoke(id, this.anyone ? null : user.id())) {
            throw new ApiException(StatusCodes.NOT_FOUND, "API key not found");
        }
        // Playback URLs don't need a key, so its streams would otherwise keep going
        this.app.streamManager().stopAllOfSession(id.toString());
        LOGGER.info("{} revoked API key {}", user.username(), id);
        exchange.setStatusCode(StatusCodes.NO_CONTENT);
    }

}
