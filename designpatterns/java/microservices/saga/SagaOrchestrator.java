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
     * @return status and log
     */
    public SagaResult run() {
        List<String> log = new ArrayList<>();
        Deque<SagaStep> completed = new ArrayDeque<>(); // stack: last completed on top
        for (SagaStep step : steps) {
            try {
                step.execute();
            } catch (RuntimeException e) {
                log.add("fail:" + step.name());
                return compensate(completed, log);
            }
            log.add("do:" + step.name());
            completed.push(step);
        }
        return new SagaResult(SagaStatus.COMPLETED, log);
    }

    private static SagaResult compensate(Deque<SagaStep> completed, List<String> log) {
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
        return new SagaResult(allUndone ? SagaStatus.COMPENSATED : SagaStatus.COMPENSATION_FAILED, log);
    }
}
