package com.tutorials.parking.model;

/**
 * The fixed facts about one spot (they never change at run time).
 *
 * @param index     position in the garage's spot array
 * @param id        human id such as {@code F1-EV-03}
 * @param floor     floor number, 0 is the entry level
 * @param type      spot type
 * @param distanceM driving distance from the entrance barrier in metres (ramps included)
 * @author Animesh Kumar Dubey
 */
public record SpotInfo(int index, String id, int floor, SpotType type, int distanceM) {
}
