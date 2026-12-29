package nl.noahvanderaa.kijkbuis.api.http;

import org.jetbrains.annotations.NotNull;

/**
 * Thrown by a {@link RequestHandler} to respond with an error. Whoever made the request sees the message.
 */
public class RequestException extends RuntimeException {

    private final int statusCode;

    /**
     * @param statusCode the HTTP status to respond with, from 400 to 599, such as 404
     * @throws IllegalArgumentException if the status isn't one for errors
     */
    public RequestException(int statusCode, @NotNull String message) {
        super(message);
        if (statusCode < 400 || statusCode > 599) {
            throw new IllegalArgumentException("An error's status must be from 400 to 599, rather than " + statusCode);
        }
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return this.statusCode;
    }

}
