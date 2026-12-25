package com.tutorials.controlplane.settings;

/**
 * A feature that can be switched on and off without a release.
 *
 * @param name its name
 * @param on   whether it is on
 * @author Animesh Kumar Dubey
 */
public record FeatureSwitch(String name, boolean on) {
}
