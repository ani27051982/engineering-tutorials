package com.tutorials.payments.webhook;

/**
 * What handling a verified webhook did.
 *
 * @author Animesh Kumar Dubey
 */
public enum WebhookOutcome {
    /** It settled a payment whose outcome we did not know (or had not yet recorded). */
    APPLIED,
    /** We had already seen this event id; nothing done. */
    DUPLICATE_EVENT,
    /** The payment already had this outcome (we learned it from the API answer); nothing done. */
    ALREADY_KNOWN,
    /**
     * The event contradicts what we recorded (succeeded at the provider, failed here; or
     * another amount or currency than we asked for): nothing done, needs a person.
     */
    CONFLICT,
    /** A type of event we do not act on (a pending charge, a payout): acknowledged, nothing done. */
    IGNORED
}
