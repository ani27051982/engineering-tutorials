/**
 * A payment system in five examples, each a package:
 *
 * <ol>
 *   <li>{@link com.tutorials.payments.idempotency} - idempotency keys: a retried request
 *       replays the first answer instead of charging twice; a key reused with a different
 *       body is refused; a concurrent duplicate is told to wait.</li>
 *   <li>{@link com.tutorials.payments.ledger} - a double-entry ledger in integer minor
 *       units: every transaction balances, corrections are reversals, never edits.</li>
 *   <li>{@link com.tutorials.payments.payment} and {@link com.tutorials.payments.psp} - the
 *       payment state machine calling a fake provider with retries, back-off and timeouts;
 *       a timeout leads to {@code UNKNOWN}, never to a guessed {@code FAILED}.</li>
 *   <li>{@link com.tutorials.payments.reconciliation} - the ledger against the provider's
 *       settlement report: missing, mismatched and unexpected entries.</li>
 *   <li>{@link com.tutorials.payments.webhook} - HMAC-SHA256 webhook signatures with a
 *       timestamp tolerance, constant-time comparison and secret rotation.</li>
 * </ol>
 *
 * <p>{@link com.tutorials.payments.PaymentService} wires them together and
 * {@link com.tutorials.payments.http.PaymentHttpServer} serves them over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
package com.tutorials.payments;
