package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import com.tutorials.springboot4.config.CatalogProperties;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/**
 * Binding {@link CatalogProperties} with Boot's {@link Binder} directly: fast, no context, and
 * exactly the binder {@code @ConfigurationProperties} uses.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CatalogPropertiesBindingTest {

    /** Binds the given flat properties to the record. */
    private static CatalogProperties bind(Map<String, String> properties) {
        return new Binder(new MapConfigurationPropertySource(properties))
                .bindOrCreate("catalog", CatalogProperties.class);
    }

    /** Boot 4.1+: an absent Optional binds to Optional.empty(), never null. */
    @Test
    void absentOptionalBindsToEmptyNotNull() {
        CatalogProperties properties = bind(Map.of("catalog.name", "Town Library"));
        assertThat(properties.motto()).isNotNull().isEmpty();
    }

    /** A present value fills the Optional. */
    @Test
    void presentOptionalIsFilled() {
        assertThat(bind(Map.of("catalog.motto", "Read more")).motto()).contains("Read more");
    }

    /** @DefaultValue applies when nothing is configured, including an empty list. */
    @Test
    void defaultsApplyWhenNothingIsConfigured() {
        CatalogProperties properties = bind(Map.of());
        assertThat(properties.name()).isEqualTo("Book Catalogue");
        assertThat(properties.featuredAuthors()).isEmpty();
        assertThat(properties.priceCacheTtl()).isEqualTo(Duration.ofMinutes(10));
    }

    /** Relaxed binding of names and lists, Duration from "30s". */
    @Test
    void relaxedNamesListsAndDurations() {
        CatalogProperties properties = bind(Map.of(
                "catalog.featured-authors[0]", "Jane Austen",
                "catalog.featured-authors[1]", "Harper Lee",
                "catalog.price-cache-ttl", "30s"));
        assertThat(properties.featuredAuthors()).containsExactly("Jane Austen", "Harper Lee");
        assertThat(properties.priceCacheTtl()).isEqualTo(Duration.ofSeconds(30));
    }
}
