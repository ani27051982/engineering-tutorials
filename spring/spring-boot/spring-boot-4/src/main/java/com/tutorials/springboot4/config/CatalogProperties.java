package com.tutorials.springboot4.config;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The application's own settings under {@code catalog.*}, bound into an immutable record.
 *
 * <p>Boot 4 details shown here:
 * <ul>
 *   <li>Records bind through their constructor with no {@code @ConstructorBinding} (true since
 *       Boot 3; Boot 2.7 needed the annotation).</li>
 *   <li>{@code Optional<String> motto}: since Boot 4.1 an absent optional constructor-bound property
 *       binds to {@code Optional.empty()} instead of {@code null}, so the record never holds a
 *       null Optional (pinned by {@code CatalogPropertiesBindingTest}).</li>
 *   <li>Since 4.2, {@code Set}s and {@code Map}s keep the order of the configuration file;
 *       {@code featuredAuthors} is a List, which always kept it.</li>
 * </ul>
 *
 * @param name            display name of the library
 * @param motto           optional tagline
 * @param featuredAuthors authors highlighted on the about page
 * @param priceCacheTtl   how long a price may be reused (shows Duration conversion: "10m", "30s")
 * @author Animesh Kumar Dubey
 */
@ConfigurationProperties("catalog")
public record CatalogProperties(
        @DefaultValue("Book Catalogue") String name,
        Optional<String> motto,
        @DefaultValue List<String> featuredAuthors,
        @DefaultValue("10m") Duration priceCacheTtl) {
}
