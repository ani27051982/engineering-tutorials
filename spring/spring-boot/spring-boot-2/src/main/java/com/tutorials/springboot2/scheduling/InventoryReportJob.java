package com.tutorials.springboot2.scheduling;

import com.tutorials.springboot2.catalog.BookRepository;
import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * A periodic job: every {@code catalog.report.interval} it snapshots the inventory.
 *
 * <p>{@code @Scheduled} methods are picked up only when scheduling is enabled
 * ({@link SchedulingConfiguration} does that behind a property). {@code fixedDelayString} accepts a
 * placeholder, so the interval lives in configuration; it waits for the previous run to finish
 * before counting the delay (unlike {@code fixedRate}).
 *
 * <p>The job is not a {@code @Component}: the configuration class creates it, so it does not
 * exist at all when scheduling is disabled. It is still easy to unit-test: call {@link #run()}.
 *
 * @author Animesh Kumar Dubey
 */
public class InventoryReportJob {

    private static final Logger log = LoggerFactory.getLogger(InventoryReportJob.class);

    private final BookRepository repository;
    private final Clock clock;
    /** Thread-safe holders: the scheduler thread writes, HTTP threads read. */
    private final AtomicReference<InventoryReport> latest = new AtomicReference<>();
    private final AtomicInteger runs = new AtomicInteger();

    /**
     * @param repository where to count books
     * @param clock      injected so tests can use a fixed clock
     */
    public InventoryReportJob(BookRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * Takes a snapshot. Runs on the scheduler's thread ("scheduling-1" by default).
     */
    @Scheduled(fixedDelayString = "${catalog.report.interval:PT1M}", initialDelayString = "${catalog.report.initial-delay:PT0S}")
    public void run() {
        InventoryReport report = new InventoryReport(repository.count(), repository.totalCopies(), clock.instant());
        latest.set(report);
        runs.incrementAndGet();
        log.debug("Inventory: {} books, {} copies", report.getBooks(), report.getCopies());
    }

    /** @return the most recent snapshot, empty before the first run */
    public Optional<InventoryReport> latest() {
        return Optional.ofNullable(latest.get());
    }

    /** @return how many times the job has run */
    public int runCount() {
        return runs.get();
    }
}
