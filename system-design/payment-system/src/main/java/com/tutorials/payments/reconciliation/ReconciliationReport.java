package com.tutorials.payments.reconciliation;

import java.util.List;

/**
 * The result of one reconciliation run.
 *
 * @param matched       external ids found identical on both sides
 * @param pending       in our ledger after the cutoff and not yet in the report (expected tomorrow)
 * @param discrepancies everything that needs a person or an automatic fix
 *
 * @author Animesh Kumar Dubey
 */
public record ReconciliationReport(List<String> matched, List<String> pending, List<Discrepancy> discrepancies) {

    /** @return true if nothing needs attention */
    public boolean clean() {
        return discrepancies.isEmpty();
    }
}
