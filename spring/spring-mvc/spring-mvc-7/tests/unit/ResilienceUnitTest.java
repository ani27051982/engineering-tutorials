package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;

import com.tutorials.springmvc7.resilience.RetryExamples;
import com.tutorials.springmvc7.resilience.WarehouseClient;
import com.tutorials.springmvc7.resilience.WarehouseUnavailableException;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests of the programmatic retry API ({@code RetryTemplate}) and of the simulated
 * warehouse. The annotation-driven variant needs a Spring context and is covered by the
 * integration suite.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ResilienceUnitTest {

    /** The simulated warehouse is deterministic: (id * 7) mod 10 copies. */
    @Test
    void warehouseAnswersDeterministically() {
        WarehouseClient warehouse = new WarehouseClient();
        assertThat(warehouse.copiesInStock(1)).isEqualTo(7);
        assertThat(warehouse.copiesInStock(3)).isEqualTo(1);
        assertThat(warehouse.calls()).isEqualTo(2);
    }

    /** Two failures, then success: invoke() returns the value after 2 retries (3 attempts). */
    @Test
    void retryTemplateRecoversFromTransientFailures() {
        WarehouseClient warehouse = new WarehouseClient();
        warehouse.failNextCalls(2);

        int copies = RetryExamples.withWarehouseRetries(() -> warehouse.copiesInStock(2));

        assertThat(copies).isEqualTo(4);
        assertThat(warehouse.calls()).isEqualTo(3);
    }

    /** Four failures with 3 retries allowed: invoke() rethrows the last failure itself. */
    @Test
    void retryTemplateGivesUpAfterMaxRetries() {
        WarehouseClient warehouse = new WarehouseClient();
        warehouse.failNextCalls(10);

        assertThatThrownBy(() -> RetryExamples.withWarehouseRetries(() -> warehouse.copiesInStock(2)))
                .isInstanceOf(WarehouseUnavailableException.class);
        assertThat(warehouse.calls()).isEqualTo(4); // 1 attempt + 3 retries
        assertThat(RetryExamples.describe(() -> warehouse.copiesInStock(2)))
                .startsWith("gave up after 3 retries");
    }

    /** Exceptions outside "includes" are not retried: one attempt only. */
    @Test
    void otherExceptionsAreNotRetried() {
        AtomicInteger attempts = new AtomicInteger();
        assertThatThrownBy(() -> RetryExamples.withWarehouseRetries(() -> {
            attempts.incrementAndGet();
            throw new IllegalArgumentException("bad input never gets better");
        })).isInstanceOf(IllegalArgumentException.class);
        assertThat(attempts).hasValue(1);
    }

    /** describe() reports a success and how many retries it needed. */
    @Test
    void describeReportsRetriesNeeded() {
        WarehouseClient warehouse = new WarehouseClient();
        warehouse.failNextCalls(1);
        assertThat(RetryExamples.describe(() -> warehouse.copiesInStock(5))).isEqualTo("ok after 1 retries");
    }
}
