package com.tutorials.springboot4.actuator;

import com.tutorials.springboot4.catalog.BookService;

import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.stereotype.Component;

/**
 * Custom health check: the catalogue is UP when it holds at least one book.
 *
 * <p>Boot 4 moved the health API out of Actuator into its own module, {@code spring-boot-health}:
 * {@code org.springframework.boot.actuate.health.*} became
 * {@code org.springframework.boot.health.contributor.*}. The idea is unchanged: the bean name
 * minus "HealthIndicator" ({@code catalog}) becomes the component name under /actuator/health.
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class CatalogHealthIndicator extends AbstractHealthIndicator {

    private final BookService books;

    /**
     * @param books the catalogue service
     */
    public CatalogHealthIndicator(BookService books) {
        super("Catalogue health check failed");
        this.books = books;
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        long count = books.count();
        // Details are shown with management.endpoint.health.show-details=always (application.yml).
        (count > 0 ? builder.up() : builder.outOfService()).withDetail("books", count);
    }
}
