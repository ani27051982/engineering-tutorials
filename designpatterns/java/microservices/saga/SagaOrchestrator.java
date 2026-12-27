package microservices.saga;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Runs a sequence of steps across services without a distributed transaction: the orchestrated
 * Saga pattern.
 *
 * <p>Steps run in order. If step {@code k} fails, steps {@code k-1 .. 0} are compensated in
 * <em>reverse</em> order (the most recent effect is undone first, as with a stack). The failed
 * step itself is not compensated: it did not complete. Log format matches {@code saga.json}.
 *
 * <p>If a compensation throws, the orchestrator logs {@code undo-failed:x}, keeps compensating the
 * remaining steps (leaving fewer half-done effects behind) and reports
 * {@link SagaStatus#COMPENSATION_FAILED}.
 *
 * @author Animesh Kumar Dubey
 */
public final class SagaOrchestrator {

    private final List<SagaStep> steps;

    /**
     * Creates the orchestrator.
     *
     * @param steps steps in execution order
     */
    public SagaOrchestrator(List<SagaStep> steps) {
        this.steps = List.copyOf(steps);
    }

    /**
     * Executes the saga.
     *
     * @return status, log and the failed step's exception, if any
     */
    public SagaResult run() {
        List<String> log = new ArrayList<>();
        Deque<SagaStep> completed = new ArrayDeque<>(); // stack: last completed on top
        for (SagaStep step : steps) {
            try {
                step.execute();
            } catch (RuntimeException e) {
                log.add("fail:" + step.name());
                return compensate(completed, log, e);
            }
            log.add("do:" + step.name());
            completed.push(step);
        }
        return new SagaResult(SagaStatus.COMPLETED, log, null);
    }

    private static SagaResult compensate(Deque<SagaStep> completed, List<String> log, RuntimeException error) {
        boolean allUndone = true;
        while (!completed.isEmpty()) {
            SagaStep step = completed.pop();
            try {
                step.compensate();
                log.add("undo:" + step.name());
            } catch (RuntimeException e) {
                log.add("undo-failed:" + step.name());
                allUndone = false;
            }
        }
        return new SagaResult(allUndone ? SagaStatus.COMPENSATED : SagaStatus.COMPENSATION_FAILED, log, error);
    }

    /**
     * Runnable demo of the Saga lesson: an order runs as three local steps (reserve stock, charge
     * card, ship). When every step succeeds the saga completes; when shipping fails, the
     * orchestrator runs the compensations of the completed steps in reverse order, so stock and
     * money end up where they started. The log shows every step.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.saga.SagaOrchestrator}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Saga: SagaOrchestrator ==");
        int[] stock = {5};
        long[] chargedCents = {0};
        for (String address : new String[] {"1 Main St", ""}) {
            SagaResult result = new SagaOrchestrator(List.of(
                    SagaStep.of("reserve_stock", () -> stock[0]--, () -> stock[0]++),
                    SagaStep.of("charge_card", () -> chargedCents[0] += 999, () -> chargedCents[0] -= 999),
                    SagaStep.of("ship", () -> {
                        if (address.isBlank()) {
                            throw new IllegalArgumentException("no shipping address");
                        }
                    }, () -> { }))).run();
            System.out.println("order to " + (address.isBlank() ? "<blank address>" : address) + " -> " + result.status());
            System.out.println("  log " + result.log());
            // There is no global transaction: consistency comes from the compensations.
            System.out.println("  stock " + stock[0] + ", charged " + chargedCents[0] + " cents");
        }
        SagaResult empty = new SagaOrchestrator(List.of()).run();
        System.out.println("saga with no steps -> " + empty.status() + ", log " + empty.log());
    }
}
