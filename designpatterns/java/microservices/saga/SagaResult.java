package microservices.saga;

import java.util.List;

/**
 * Result of {@link SagaOrchestrator#run()}.
 *
 * @param status final status
 * @param log entries {@code do:x}, {@code fail:x}, {@code undo:x} (and {@code undo-failed:x}) in order
 *
 * @author Animesh Kumar Dubey
 */
public record SagaResult(SagaStatus status, List<String> log) {

    /**
     * Copies the log.
     *
     * @param status final status
     * @param log ordered log entries
     */
    public SagaResult {
        log = List.copyOf(log);
    }
}
