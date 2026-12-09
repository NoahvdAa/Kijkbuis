package nl.noahvanderaa.kijkbuis.auth;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * What a session was started on, roughly, so users can tell their sessions apart.
 *
 * @param browser the browser, such as Firefox, or null if it's not recognised
 * @param os      the operating system, such as macOS, or null if it's not recognised
 */
public record Device(@Nullable String browser, @Nullable String os) {

    /**
     * Recognises the most common browsers and operating systems, including those of smart TVs. Browsers tend to claim
     * to be others too (Edge says it's Chrome and Safari, Chrome says it's Safari), so the most specific ones go first.
     */
    @NotNull
    public static Device fromUserAgent(@Nullable String userAgent) {
        if (userAgent == null) {
            return new Device(null, null);
        }
        return new Device(browser(userAgent), os(userAgent));
    }

    @Nullable
    private static String browser(@NotNull String userAgent) {
        if (containsAny(userAgent, "Edg/", "EdgA/", "EdgiOS/")) {
            return "Edge";
        }
        if (containsAny(userAgent, "OPR/", "Opera")) {
            return "Opera";
        }
        if (userAgent.contains("SamsungBrowser/")) {
            return "Samsung Internet";
        }
        if (userAgent.contains("Vivaldi/")) {
            return "Vivaldi";
        }
        if (containsAny(userAgent, "Firefox/", "FxiOS/")) {
            return "Firefox";
        }
        if (containsAny(userAgent, "Chrome/", "CriOS/", "Chromium/")) {
            return "Chrome";
        }
        if (userAgent.contains("Safari/") && userAgent.contains("Version/")) {
            return "Safari";
        }
        return null;
    }

    @Nullable
    private static String os(@NotNull String userAgent) {
        // Before Linux, since TVs and Android are Linux too
        if (userAgent.contains("Tizen")) {
            return "Tizen";
        }
        if (containsAny(userAgent, "Web0S", "webOS")) {
            return "webOS";
        }
        if (userAgent.contains("Android")) {
            return "Android";
        }
        if (userAgent.contains("CrOS")) {
            return "ChromeOS";
        }
        // Before macOS, since they say they're "like Mac OS X"
        if (userAgent.contains("iPhone")) {
            return "iOS";
        }
        if (userAgent.contains("iPad")) {
            return "iPadOS";
        }
        if (userAgent.contains("Windows")) {
            return "Windows";
        }
        if (userAgent.contains("Macintosh")) {
            return "macOS";
        }
        if (userAgent.contains("Linux")) {
            return "Linux";
        }
        return null;
    }

    private static boolean containsAny(@NotNull String userAgent, @NotNull String... parts) {
        for (String part : parts) {
            if (userAgent.contains(part)) {
                return true;
            }
        }
        return false;
    }

}
