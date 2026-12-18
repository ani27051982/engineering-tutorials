package com.tutorials.parking.pricing;

import java.util.List;

/**
 * The price of a stay, with every rule's line so the driver (and the support desk) can see
 * why.
 *
 * @param minutes      length of the stay in minutes (rounded up)
 * @param surge        surge multiplier locked at entry
 * @param parkingMinor parking time after grace, tiers, surge, cap, night and lost rules
 * @param energyMinor  EV charging energy
 * @param feesMinor    reservation and other fees
 * @param totalMinor   parking + energy + fees
 * @param paidMinor    already paid (pay station)
 * @param dueMinor     what is owed now
 * @param lines        receipt lines in rule order
 * @author Animesh Kumar Dubey
 */
public record Quote(long minutes, double surge, long parkingMinor, long energyMinor, long feesMinor, long totalMinor,
                    long paidMinor, long dueMinor, List<QuoteLine> lines) {
}
