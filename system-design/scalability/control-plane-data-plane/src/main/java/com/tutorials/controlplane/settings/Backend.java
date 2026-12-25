package com.tutorials.controlplane.settings;

import java.util.List;

/**
 * A service behind the gateways.
 *
 * @param name      its name; routes refer to it
 * @param addresses one to three times {@code host:port}
 * @author Animesh Kumar Dubey
 */
public record Backend(String name, List<String> addresses) {

    /** Copies the list. */
    public Backend {
        addresses = List.copyOf(addresses);
    }
}
