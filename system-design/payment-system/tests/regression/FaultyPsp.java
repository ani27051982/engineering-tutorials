package regression;

import com.tutorials.payments.psp.ChargeRequest;
import com.tutorials.payments.psp.ProviderCharge;
import com.tutorials.payments.psp.ProviderRefund;
import com.tutorials.payments.psp.ProviderUnavailableException;
import com.tutorials.payments.routing.PspAttempt;
import com.tutorials.payments.routing.RoutedPsp;
import java.time.Instant;
import java.util.Optional;

/**
 * A provider seen through faults on our side of the line: the process that dies in the middle
 * of a call, a connection that breaks after the card was charged, a refund API that is down.
 *
 * @author Animesh Kumar Dubey
 */
final class FaultyPsp implements RoutedPsp {

    /** Our process is gone: an Error, because no handler of ours can catch the end of its own process. */
    static final class ProcessDied extends Error {
        private static final long serialVersionUID = 1L;
    }

    /** Which faults come next (each happens once), shared by the providers of one test. */
    static final class Faults {
        String dieBeforeTheCallTo;
        String dieAfterTheCallTo;
        Runnable duringTheCall;
        boolean breakAfterTheCall;
        int refundsRefused;
        int statusErrors;
    }

    private final RoutedPsp real;
    private final Faults faults;

    FaultyPsp(RoutedPsp real, Faults faults) {
        this.real = real;
        this.faults = faults;
    }

    @Override
    public String name() {
        return real.name();
    }

    @Override
    public long feeFor(long amountMinor) {
        return real.feeFor(amountMinor);
    }

    @Override
    public PspAttempt attempt(ChargeRequest request, Instant now) {
        if (name().equals(faults.dieBeforeTheCallTo)) {
            faults.dieBeforeTheCallTo = null;
            throw new ProcessDied();
        }
        if (faults.duringTheCall != null) {
            Runnable meanwhile = faults.duringTheCall;
            faults.duringTheCall = null;
            meanwhile.run();
        }
        PspAttempt answer = real.attempt(request, now);
        if (name().equals(faults.dieAfterTheCallTo)) {
            faults.dieAfterTheCallTo = null;
            throw new ProcessDied();
        }
        if (faults.breakAfterTheCall) {
            faults.breakAfterTheCall = false;
            throw new IllegalStateException("connection reset");
        }
        return answer;
    }

    @Override
    public Optional<ProviderCharge> statusOf(String idempotencyKey, Instant now) {
        if (faults.statusErrors > 0) {
            faults.statusErrors--;
            throw new IllegalStateException("unreadable answer");
        }
        return real.statusOf(idempotencyKey, now);
    }

    @Override
    public ProviderRefund refund(String idempotencyKey, String chargeId, long amountMinor, Instant now) {
        if (faults.refundsRefused > 0) {
            faults.refundsRefused--;
            throw new ProviderUnavailableException("refund API returned 503");
        }
        return real.refund(idempotencyKey, chargeId, amountMinor, now);
    }
}
