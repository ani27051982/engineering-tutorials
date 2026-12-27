package microservices.saga;

import java.util.List;

/**
 * Result of {@link SagaOrchestrator#run()}.
 *
 * @param status final status
 * @param log entries {@code do:x}, {@code fail:x}, {@code undo:x} (and {@code undo-failed:x}) in order
 * @param error what the failed step threw, or {@code null} when the saga completed
 *
 * @author Animesh Kumar Dubey
 */
public record SagaResult(SagaStatus status, List<String> log, RuntimeException error) {

    /**
     * Copies the log.
     *
     * @param status final status
     * @param log ordered log entries
     * @param error the failed step's exception, or {@code null}
     */
    public SagaResult {
        log = List.copyOf(log);
    }
}
