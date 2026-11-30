package nl.noahvanderaa.kijkbuis.http.handler.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.undertow.server.HttpServerExchange;
import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import nl.noahvanderaa.kijkbuis.http.Responses;
import nl.noahvanderaa.kijkbuis.http.handler.AuthenticatedHandler;
import nl.noahvanderaa.kijkbuis.plugin.UiRegistry;
import nl.noahvanderaa.kijkbuis.user.User;
import org.jetbrains.annotations.NotNull;

/**
 * Lists the pages plugins add next to the channels and the guide that the user may see, with their sub-pages, for the
 * links in the menus.
 */
public class ListViewerPagesHandler extends AuthenticatedHandler {

    public ListViewerPagesHandler(@NotNull KijkbuisApp app) {
        super(app);
    }

    @Override
    public void handleRequest(@NotNull User user, @NotNull HttpServerExchange exchange) {
        UiRegistry registry = this.app.uiRegistry();
        JsonArray pages = new JsonArray();
        for (UiRegistry.RegisteredPage page : registry.viewerPages(user)) {
            JsonObject obj = new JsonObject();
            obj.addProperty("plugin", page.plugin().id());
            obj.addProperty("id", page.id());
            obj.addProperty("title", page.title());
            JsonArray subPages = new JsonArray();
            for (UiRegistry.RegisteredPage subPage : registry.pages(UiRegistry.Area.VIEWER, page.plugin().id(), page.id())) {
                JsonObject item = new JsonObject();
                item.addProperty("id", subPage.id());
                item.addProperty("title", subPage.title());
                subPages.add(item);
            }
            obj.add("subPages", subPages);
            pages.add(obj);
        }
        Responses.json(exchange, pages);
    }

}
