package com.tutorials.springboot2.actuator;

import com.tutorials.springboot2.catalog.BookRepository;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Custom Actuator health check, shown under {@code /actuator/health} as component {@code catalog}
 * (the bean name minus the "HealthIndicator" suffix).
 *
 * <p>Boot already checks the database ({@code db}) and disk space; this one adds a business view:
 * the catalogue is UP when the books table can be queried, with the counts as details. An
 * exception makes it DOWN, and the overall status (used by load balancers / Kubernetes probes)
 * becomes DOWN as well.
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class CatalogHealthIndicator implements HealthIndicator {

    private final BookRepository repository;

    /**
     * @param repository used to count books and copies
     */
    public CatalogHealthIndicator(BookRepository repository) {
        this.repository = repository;
    }

    /**
     * Called on every request to the health endpoint (keep it fast!).
     *
     * @return UP with {@code books} and {@code copies} details, or DOWN with the error
     */
    @Override
    public Health health() {
        try {
            return Health.up()
                    .withDetail("books", repository.count())
                    .withDetail("copies", repository.totalCopies())
                    .build();
        } catch (RuntimeException ex) {
            // withException adds the exception class and message as the "error" detail.
            return Health.down(ex).build();
        }
    }
}
