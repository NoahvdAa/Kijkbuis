package nl.noahvanderaa.kijkbuis.task;

import nl.noahvanderaa.kijkbuis.KijkbuisApp;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;

public class FlushLastSeenTask implements Runnable {

    private static final Logger LOGGER = LogManager.getLogger(FlushLastSeenTask.class);
    private final KijkbuisApp app;

    public FlushLastSeenTask(@NotNull KijkbuisApp app) {
        this.app = app;
    }

    @Override
    public void run() {
        // Catch everything, an exception would cancel all future runs of this task
        try {
            this.app.lastSeenTracker().flush();
        } catch (Exception ex) {
            LOGGER.warn("Failed to save when users and sessions were last seen", ex);
        }
    }

}
