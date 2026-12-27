package com.tutorials.parking.service;

import com.tutorials.parking.pricing.Tariff;

/**
 * Settings of the parking service. Public fields so examples can flip one design choice at a
 * time and show what it changes.
 *
 * @author Animesh Kumar Dubey
 */
public final class ServiceConfig {

    /** What an exit gate does when the payment cannot be completed (provider down or timing out). */
    public enum OnPaymentFailure {
        /** Keep the barrier closed; the driver waits or calls an attendant. */
        HOLD,
        /** Open the barrier and bill later by plate (deferred billing, a known amount at risk). */
        DEFER
    }

    /** Prices. */
    public Tariff tariff = Tariff.standard();
    /** {@code naive}, {@code floor-lock} or {@code cas}. */
    public String allocator = "cas";
    /** {@code nearest}, {@code fill-floor}, {@code ev-first} or {@code spread}. */
    public String strategy = "ev-first";
    /** Exit gate behaviour when payment fails. */
    public OnPaymentFailure onPaymentFailure = OnPaymentFailure.HOLD;
    /** Ticket transitions by compare-and-set (false only in the double-exit bug example). */
    public boolean exitStateCas = true;
    /** Provider calls per payment. */
    public int paymentAttempts = 3;
    /** First backoff ceiling between payment attempts. */
    public long paymentBackoffMicros = 200_000;
    /** The bug: a new provider key per retry. */
    public boolean freshKeyPerRetry = false;
    /** Idempotency keys kept for 24 h. */
    public long idempotencyTtlMillis = 24 * 3_600_000L;
    /** Share of each type that may be reserved. */
    public double reservationQuota = 0.3;
    /** Minutes before the start that a reservation's spot is held. */
    public int holdLeadMinutes = 15;
    /** Minutes after the start before a no-show is released. */
    public int noShowGraceMinutes = 15;
    /** Bookings whose hold begins within this many minutes count against walk-ins. */
    public int protectWindowMinutes = 30;
    /** Key shared by pay stations and gates for paid tokens. */
    public String siteSecret = "demo-site-secret";
}
