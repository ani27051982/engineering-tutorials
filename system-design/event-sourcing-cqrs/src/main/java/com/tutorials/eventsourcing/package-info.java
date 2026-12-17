/**
 * Event sourcing and CQRS, taught with a bank account.
 *
 * <p>Instead of storing the current balance and overwriting it, the system stores
 * every fact that happened to an account ({@code AccountOpened}, {@code MoneyDeposited},
 * {@code MoneyWithdrawn}) in an append-only log, and derives the balance by replaying
 * those facts. CQRS (command query responsibility segregation) then splits the
 * write side (commands validated against the aggregate, events appended to the store)
 * from the read side (projections that turn events into query-friendly views).
 *
 * <p>The five worked examples, one package each:
 * <ol>
 *   <li>{@link com.tutorials.eventsourcing.domain} - the aggregate and its events;</li>
 *   <li>{@link com.tutorials.eventsourcing.store} - an append-only event store with
 *       optimistic concurrency (expected version);</li>
 *   <li>rebuilding state by replay ({@code BankAccount.replay}, {@code AccountSummaryProjection.rebuild});</li>
 *   <li>{@link com.tutorials.eventsourcing.snapshot} - snapshots every N events;</li>
 *   <li>{@link com.tutorials.eventsourcing.command} and
 *       {@link com.tutorials.eventsourcing.projection} - the command handler (write side)
 *       and a read-model projection (query side), served over HTTP by
 *       {@link com.tutorials.eventsourcing.http}.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
package com.tutorials.eventsourcing;
