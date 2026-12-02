package nl.noahvanderaa.kijkbuis.http.handler.plugin;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.plugin.PluginManager;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;

import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Adds a plugin, or a new version of one, with its jar as the request body. It's off until an admin turns it on, and
 * only starts when Kijkbuis starts again. Only works when the config allows uploads, since a plugin can run any code.
 */
public class UploadPluginHandler extends AuthenticatedHandler {

    private static final Logger LOGGER = LogManager.getLogger(UploadPluginHandler.class);

    public UploadPluginHandler(@NotNull KijkbuisApp app) {
        super(app, Privilege.ADMIN);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) throws Exception {
        if (!this.app.config().plugins().allowUploads()) {
            throw new ApiException(StatusCodes.FORBIDDEN, "Uploading plugins is turned off in the config");
        }
        byte[] jar = exchange.getInputStream().readNBytes(PluginManager.MAX_UPLOAD_BYTES + 1);
        if (jar.length > PluginManager.MAX_UPLOAD_BYTES) {
            throw new ApiException(StatusCodes.REQUEST_ENTITY_TOO_LARGE, "Plugins can be up to " + PluginManager.MAX_UPLOAD_BYTES / 1024 / 1024 + " MB");
        }
        String id;
        try {
            id = this.app.pluginManager().upload(jar);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(StatusCodes.BAD_REQUEST, ex.getMessage());
        }
        LOGGER.info("{} uploaded plugin {} ({} bytes, SHA-256 {})", user.username(), id, jar.length,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar)));
        Responses.json(exchange, StatusCodes.CREATED, PluginJson.find(this.app, id));
    }

}
