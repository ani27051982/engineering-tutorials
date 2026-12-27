package com.tutorials.eventsourcing.projection;

import java.time.Instant;

/**
 * One row of the read model: everything the "account overview" screen needs,
 * precomputed so that a query is a single map lookup.
 *
 * @param accountId        the account
 * @param owner            owner name
 * @param balanceCents     current balance
 * @param transactionCount events that moved money: deposits, withdrawals and transfer debits, credits and refunds
 * @param version          stream version this row reflects (lets clients detect
 *                         a read model that lags behind their own write)
 * @param lastActivity     when the latest event was recorded
 *
 * @author Animesh Kumar Dubey
 */
public record AccountSummary(String accountId, String owner, long balanceCents, int transactionCount,
                             long version, Instant lastActivity) {
}
