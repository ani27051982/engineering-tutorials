package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tutorials.springboot2.catalog.BookRepository;
import com.tutorials.springboot2.scheduling.InventoryReport;
import com.tutorials.springboot2.scheduling.InventoryReportJob;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests of the scheduled job: a {@code @Scheduled} method is just a method, so the test calls
 * it directly with a fixed {@link Clock} instead of waiting for a scheduler.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InventoryReportJobTest {

    private final BookRepository repository = mock(BookRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2024-01-01T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void hasNoReportBeforeTheFirstRun() {
        InventoryReportJob job = new InventoryReportJob(repository, clock);
        assertThat(job.latest()).isEmpty();
        assertThat(job.runCount()).isZero();
    }

    @Test
    void eachRunStoresAFreshSnapshot() {
        when(repository.count()).thenReturn(4L, 5L);
        when(repository.totalCopies()).thenReturn(10L, 12L);
        InventoryReportJob job = new InventoryReportJob(repository, clock);

        job.run();
        job.run();

        InventoryReport report = job.latest().orElseThrow();
        assertThat(report.getBooks()).isEqualTo(5L);
        assertThat(report.getCopies()).isEqualTo(12L);
        assertThat(report.getCreatedAt()).isEqualTo(Instant.parse("2024-01-01T10:00:00Z"));
        assertThat(job.runCount()).isEqualTo(2);
    }
}
