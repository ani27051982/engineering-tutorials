package com.tutorials.saga.system;

import java.util.List;

/**
 * The end-to-end check that the sagas left every service in agreement.
 *
 * <p>A saga is <b>inconsistent</b> when the services disagree about it: COMPLETED but the
 * card was not charged exactly once, the shipment not booked exactly once, the
 * reservation not committed or the order not approved; COMPENSATED but money or a
 * shipment left behind, a reservation still holding stock, or the order not rejected;
 * FAILED; or, still running, already charged or shipped twice. This number must be 0.
 *
 * @param sagas          sagas checked
 * @param completed      ended COMPLETED
 * @param compensated    ended COMPENSATED
 * @param failed         ended FAILED
 * @param open           not ended
 * @param stuck          not ended and flagged by the sweeper
 * @param inconsistent   sagas whose services disagree (must be 0)
 * @param stockImbalance units lost or invented over all SKUs (must be 0)
 * @param examples       the first few problems, one line each
 * @author Animesh Kumar Dubey
 */
public record ConsistencyReport(int sagas, int completed, int compensated, int failed, int open, int stuck,
                                int inconsistent, long stockImbalance, List<String> examples) {
}
