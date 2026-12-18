package com.tutorials.parking.events;

import com.tutorials.parking.model.SpotType;

/**
 * "Floor {@code floor} of site {@code siteId} now has {@code free} free {@code type} spots."
 *
 * <p>The event carries the absolute count and a per-site sequence number, not a delta. A
 * consumer that receives events late, twice or out of order keeps the one with the highest
 * sequence number and is right again as soon as the next event arrives. A consumer of deltas
 * ("one more car") would drift forever after one lost or reordered message (bug test
 * {@code bugBoardAppliedReorderedDeltasAndShowedFreeSpotsThatWereTaken}).
 *
 * @param siteId   site
 * @param seq      per-site sequence number, increasing
 * @param floor    floor
 * @param type     spot type
 * @param free     free spots of that type on that floor after the change
 * @param capacity spots of that type on that floor
 * @param atMillis when the change happened
 * @author Animesh Kumar Dubey
 */
public record OccupancyEvent(String siteId, long seq, int floor, SpotType type, int free, int capacity,
                             long atMillis) {
}
