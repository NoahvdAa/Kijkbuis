package nl.noahvanderaa.kijkbuis.http.handler.apikey;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.auth.ApiKeyManager;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.http.Requests;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * Makes an API key for the user. This is the only time the key itself is sent.
 */
public class CreateApiKeyHandler extends AuthenticatedHandler {

    private static final Logger LOGGER = LogManager.getLogger(CreateApiKeyHandler.class);
    private static final int MAX_NAME_LENGTH = 100;

    public CreateApiKeyHandler(@NotNull KijkbuisApp app) {
        super(app);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        JsonObject body = Requests.jsonBody(exchange);
        String name = readName(body);
        Instant expiresAt = readExpiry(body);

        ApiKeyManager.CreatedApiKey created = this.app.apiKeyManager().create(user, name, expiresAt);
        LOGGER.info("{} made API key {}", user.username(), created.key().id());
        JsonObject obj = created.key().serialize();
        obj.addProperty("token", created.token());
        Responses.json(exchange, StatusCodes.CREATED, obj);
    }

    @NotNull
    private static String readName(@NotNull JsonObject body) {
        String name = isString(body.get("name")) ? body.get("name").getAsString().strip() : "";
        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            throw new ApiException(StatusCodes.BAD_REQUEST, "name must be 1 to " + MAX_NAME_LENGTH + " characters");
        }
        return name;
    }

    @Nullable
    private static Instant readExpiry(@NotNull JsonObject body) {
        JsonElement element = body.get("expiresAt");
        if (element == null || element.isJsonNull()) {
            return null;
        }
        Instant expiresAt;
        try {
            expiresAt = isString(element) ? Instant.parse(element.getAsString()) : null;
        } catch (DateTimeParseException ex) {
            expiresAt = null;
        }
        if (expiresAt == null || !expiresAt.isAfter(Instant.now())) {
            throw new ApiException(StatusCodes.BAD_REQUEST, "expiresAt must be a later time, such as 2027-10-26T20:00:00Z, or null");
        }
        return expiresAt;
    }

    private static boolean isString(@Nullable JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString();
    }

}
