package com.tutorials.payments.reconciliation;

import com.tutorials.payments.ledger.LedgerTransaction;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Compares our ledger with the provider's settlement report (example 4).
 *
 * <p>Our ledger says what we believe happened; the report says what the provider will
 * actually pay out. They are joined on the provider's id (charge or refund id) and every
 * row lands in one bucket:
 * <ul>
 *   <li><b>matched</b>: same type, amount and currency on both sides;</li>
 *   <li><b>mismatched</b>: both sides know it but disagree (partial capture, currency bug);</li>
 *   <li><b>missing from provider</b>: we booked money the provider does not report;</li>
 *   <li><b>unexpected in report</b>: the provider moved money we never booked; the classic
 *       cause is a charge that succeeded after our request timed out and we marked the
 *       payment failed;</li>
 *   <li><b>duplicate</b>, in our ledger or in the report: the same provider id twice on one
 *       side. The first one is compared as usual, every further one is a discrepancy: money
 *       booked twice, or about to be paid out twice;</li>
 *   <li><b>pending</b>: booked after the report's cutoff; settlement files lag by a day, so
 *       these are not errors yet.</li>
 * </ul>
 * Reconciliation is how a payment system finds the bugs and outages that every other
 * safeguard missed; real systems run it daily and alert on any discrepancy.
 *
 * @author Animesh Kumar Dubey
 */
public final class Reconciler {

    private Reconciler() {
    }

    /**
     * @param ledgerRows     our CAPTURE and REFUND transactions
     * @param receivableOf   currency to the receivable account whose movement is the amount
     * @param report         the provider's settlement lines
     * @param cutoff         rows posted after this are pending, not missing
     * @return the buckets, each sorted by external id
     */
    public static ReconciliationReport reconcile(List<LedgerTransaction> ledgerRows,
                                                 Function<String, String> receivableOf,
                                                 List<SettlementLine> report, Instant cutoff) {
        List<Discrepancy> problems = new ArrayList<>();
        Map<String, LedgerTransaction> ours = new TreeMap<>();
        for (LedgerTransaction tx : ledgerRows) {
            if ((tx.kind().equals("CAPTURE") || tx.kind().equals("REFUND")) && tx.externalId() != null) {
                if (ours.putIfAbsent(tx.externalId(), tx) != null) {
                    problems.add(new Discrepancy(Discrepancy.Kind.DUPLICATE_IN_LEDGER, tx.externalId(),
                            tx.reference(), amount(tx, receivableOf), 0, tx.kind()));
                }
            }
        }
        Map<String, SettlementLine> theirs = new LinkedHashMap<>();
        for (SettlementLine line : report) {
            if (theirs.putIfAbsent(line.externalId(), line) != null) {
                problems.add(new Discrepancy(Discrepancy.Kind.DUPLICATE_IN_REPORT, line.externalId(),
                        line.reference(), 0, line.grossMinor(), line.type().name()));
            }
        }
        List<String> matched = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        for (Map.Entry<String, LedgerTransaction> e : ours.entrySet()) {
            LedgerTransaction tx = e.getValue();
            long amount = amount(tx, receivableOf);
            SettlementLine line = theirs.remove(e.getKey());
            if (line == null) {
                if (tx.postedAt().isAfter(cutoff)) {
                    pending.add(e.getKey());
                } else {
                    problems.add(new Discrepancy(Discrepancy.Kind.MISSING_FROM_PROVIDER, e.getKey(), tx.reference(),
                            amount, 0, tx.kind()));
                }
                continue;
            }
            String type = tx.kind().equals("CAPTURE") ? "CHARGE" : "REFUND";
            List<String> diffs = new ArrayList<>();
            if (line.grossMinor() != amount) {
                diffs.add("amount");
            }
            if (!line.currency().equals(tx.currency())) {
                diffs.add("currency " + tx.currency() + " vs " + line.currency());
            }
            if (!line.type().name().equals(type)) {
                diffs.add("type " + type + " vs " + line.type());
            }
            if (diffs.isEmpty()) {
                matched.add(e.getKey());
            } else {
                problems.add(new Discrepancy(Discrepancy.Kind.MISMATCHED, e.getKey(), tx.reference(), amount,
                        line.grossMinor(), String.join("; ", diffs)));
            }
        }
        for (SettlementLine line : new TreeMap<>(theirs).values()) {
            problems.add(new Discrepancy(Discrepancy.Kind.UNEXPECTED_IN_REPORT, line.externalId(), line.reference(), 0,
                    line.grossMinor(), line.type().name()));
        }
        problems.sort((a, b) -> a.externalId().compareTo(b.externalId()));
        return new ReconciliationReport(List.copyOf(matched), List.copyOf(pending), List.copyOf(problems));
    }

    private static long amount(LedgerTransaction tx, Function<String, String> receivableOf) {
        return Math.abs(tx.netDebit(receivableOf.apply(tx.currency())));
    }
}
