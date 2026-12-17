package unit.microservices.saga;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import microservices.saga.SagaOrchestrator;
import microservices.saga.SagaResult;
import microservices.saga.SagaStatus;
import microservices.saga.SagaStep;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for SagaOrchestrator.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SagaOrchestratorTest {

    private final List<String> effects = new ArrayList<>();

    private SagaStep step(String name, boolean fail) {
        return SagaStep.of(name, () -> {
            if (fail) {
                throw new IllegalStateException(name + " failed");
            }
            effects.add("+" + name);
        }, () -> effects.add("-" + name));
    }

    @Test
    void allStepsSucceed() {
        SagaResult r = new SagaOrchestrator(List.of(step("a", false), step("b", false))).run();
        assertEquals(SagaStatus.COMPLETED, r.status());
        assertEquals(List.of("do:a", "do:b"), r.log());
        assertEquals(List.of("+a", "+b"), effects);
    }

    @Test
    void failureCompensatesCompletedStepsInReverse() {
        SagaResult r = new SagaOrchestrator(List.of(step("a", false), step("b", false), step("c", true),
                step("d", false))).run();
        assertEquals(SagaStatus.COMPENSATED, r.status());
        assertEquals(List.of("do:a", "do:b", "fail:c", "undo:b", "undo:a"), r.log());
        assertEquals(List.of("+a", "+b", "-b", "-a"), effects); // d never ran
    }

    @Test
    void firstStepFailureHasNothingToUndo() {
        SagaResult r = new SagaOrchestrator(List.of(step("a", true), step("b", false))).run();
        assertEquals(List.of("fail:a"), r.log());
        assertEquals(SagaStatus.COMPENSATED, r.status());
    }

    @Test
    void failingCompensationIsReportedAndTheRestStillRun() {
        SagaStep stubborn = SagaStep.of("b", () -> effects.add("+b"), () -> {
            throw new IllegalStateException("cannot undo");
        });
        SagaResult r = new SagaOrchestrator(List.of(step("a", false), stubborn, step("c", true))).run();
        assertEquals(SagaStatus.COMPENSATION_FAILED, r.status());
        assertEquals(List.of("do:a", "do:b", "fail:c", "undo-failed:b", "undo:a"), r.log());
    }

    @Test
    void emptySagaCompletes() {
        assertEquals(SagaStatus.COMPLETED, new SagaOrchestrator(List.of()).run().status());
    }
}
