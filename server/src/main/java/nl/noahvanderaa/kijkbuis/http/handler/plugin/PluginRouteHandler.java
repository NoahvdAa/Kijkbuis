package nl.noahvanderaa.kijkbuis.http.handler.plugin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.http.RequestException;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.http.Requests;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.plugin.RouteRegistry;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;

/**
 * Hands requests from scripts and other services to the plugin whose route they're for. The path is /api/plugins/&lt;plugin
 * id&gt;/routes/&lt;route&gt;. The plugin decides what the user may see.
 */
public class PluginRouteHandler extends AuthenticatedHandler {

    private static final Logger LOGGER = LogManager.getLogger(PluginRouteHandler.class);

    public PluginRouteHandler(@NotNull KijkbuisApp app) {
        super(app);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) {
        String plugin = Requests.pathParam(exchange, "plugin");
        // The route is the rest of the path, which can have slashes in it
        String path = Requests.pathParam(exchange, "*");
        RouteRegistry.RegisteredRoute route = path != null ? this.app.routeRegistry().route(plugin, path) : null;
        if (route == null) {
            throw new ApiException(StatusCodes.NOT_FOUND, "Not found");
        }

        JsonElement body;
        try {
            body = toJson(route.handler().handle(user, (name) -> Requests.queryParam(exchange, name)));
        } catch (RequestException ex) {
            throw new ApiException(ex.statusCode(), Objects.requireNonNullElse(ex.getMessage(), "This request can't be handled"));
        } catch (Exception | LinkageError ex) {
            LOGGER.error("{} failed to handle a request from {} to {}", route.plugin().name(), user.username(), path, ex);
            throw new ApiException(StatusCodes.INTERNAL_SERVER_ERROR, "Something went wrong while handling this request");
        }
        Responses.json(exchange, body);
    }

    /**
     * Plugins can't see Gson, so they respond with plain Java objects.
     */
    @NotNull
    private static JsonElement toJson(@Nullable Object value) {
        return switch (value) {
            case null -> JsonNull.INSTANCE;
            case String string -> new JsonPrimitive(string);
            case Number number -> new JsonPrimitive(number);
            case Boolean bool -> new JsonPrimitive(bool);
            case Map<?, ?> map -> {
                JsonObject obj = new JsonObject();
                map.forEach((key, item) -> {
                    if (!(key instanceof String name)) {
                        throw new IllegalArgumentException("The keys of a map in a response must be text, rather than " + key);
                    }
                    obj.add(name, toJson(item));
                });
                yield obj;
            }
            case Iterable<?> items -> {
                JsonArray array = new JsonArray();
                items.forEach((item) -> array.add(toJson(item)));
                yield array;
            }
            default -> throw new IllegalArgumentException("A response can't have a " + value.getClass().getName() + " in it");
        };
    }

}
