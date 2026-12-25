package com.tutorials.controlplane.settings;

/**
 * Sends a part of the paths to a backend.
 *
 * @param prefix  a path such as {@code /orders}; it covers {@code /orders} and {@code /orders/7}, not {@code /ordersx}
 * @param backend name of the backend
 * @param onlyIf  a feature switch that must be on, or an empty text
 * @author Animesh Kumar Dubey
 */
public record Route(String prefix, String backend, String onlyIf) {

    /**
     * Whether a path belongs to this route.
     *
     * @param path path of a request
     * @return true if it does
     */
    public boolean covers(String path) {
        return path.startsWith(prefix) && (path.length() == prefix.length() || path.charAt(prefix.length()) == '/');
    }
}
