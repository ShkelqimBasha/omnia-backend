package com.omnia.backend.dto.request;

/**
 * One opened public page, sent by the web. {@code visitor} is a key the web derives from the
 * request (never the IP itself); it is hashed again here with the day's salt before it is stored.
 */
public record PageViewRequest(String path, String source, String visitor) {
}
