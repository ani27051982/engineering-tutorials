package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tutorials.springboot2.actuator.CatalogHealthIndicator;
import com.tutorials.springboot2.actuator.CatalogInfoContributor;
import com.tutorials.springboot2.actuator.CatalogStatsEndpoint;
import com.tutorials.springboot2.catalog.BookRepository;
import com.tutorials.springboot2.config.CatalogProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.actuate.info.Info;

/**
 * Unit tests of the Actuator extensions. Health indicators, info contributors and endpoints are
 * ordinary objects, so they can be called directly without starting the management server.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ActuatorComponentsTest {

    private final BookRepository repository = mock(BookRepository.class);

    @Test
    void healthIsUpWithCounts() {
        when(repository.count()).thenReturn(3L);
        when(repository.totalCopies()).thenReturn(8L);

        Health health = new CatalogHealthIndicator(repository).health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("books", 3L).containsEntry("copies", 8L);
    }

    @Test
    void healthIsDownWhenTheDatabaseFails() {
        when(repository.count()).thenThrow(new IllegalStateException("database is gone"));

        Health health = new CatalogHealthIndicator(repository).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails().get("error").toString()).contains("database is gone");
    }

    @Test
    void infoContributorPublishesNameAndLoanDays() {
        CatalogProperties properties = new CatalogProperties("Test Library", 10, Duration.ofDays(21), List.of(), false);
        Info.Builder builder = new Info.Builder();

        new CatalogInfoContributor(properties).contribute(builder);

        assertThat(builder.build().getDetails().get("catalog"))
                .isEqualTo(Map.of("name", "Test Library", "loanPeriodDays", 21L));
    }

    @Test
    void statsEndpointReadsTheRepository() {
        when(repository.count()).thenReturn(2L);
        when(repository.totalCopies()).thenReturn(5L);
        when(repository.findByAuthorIgnoreCaseOrderByTitleAsc("Eric Evans")).thenReturn(List.of());
        CatalogStatsEndpoint endpoint = new CatalogStatsEndpoint(repository);

        assertThat(endpoint.stats()).containsEntry("books", 2L).containsEntry("copies", 5L);
        assertThat(endpoint.byAuthor("Eric Evans")).containsEntry("books", 0);
    }
}
