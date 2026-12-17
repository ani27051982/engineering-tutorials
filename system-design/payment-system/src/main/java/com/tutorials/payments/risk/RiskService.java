package com.tutorials.payments.risk;

import java.time.Instant;

/**
 * A fraud and risk scoring service (a model behind an RPC in production).
 *
 * @author Animesh Kumar Dubey
 */
public interface RiskService {

    /**
     * Scores a payment. Implementations report how long the answer took, so the gate can
     * enforce its budget on a virtual clock as well as a real one.
     *
     * @param request the payment
     * @param now     when the call starts
     * @return the verdict
     */
    RiskVerdict assess(RiskRequest request, Instant now);
}
