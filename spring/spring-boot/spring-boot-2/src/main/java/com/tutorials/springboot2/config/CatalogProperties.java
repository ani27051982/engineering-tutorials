package com.tutorials.springboot2.config;

import java.time.Duration;
import java.util.List;
import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Type-safe settings of the catalogue, bound from {@code catalog.*} in application.yml.
 *
 * <p>This is <b>constructor binding</b> (Boot 2.2+): the object is immutable, all values arrive
 * through the constructor and there are no setters. In Boot 2.x the class must be marked with
 * {@code @ConstructorBinding}; Boot 3 made the annotation unnecessary when there is a single
 * constructor (and moved it to {@code org.springframework.boot.context.properties.bind}).
 *
 * <p>Other things worth noticing:
 * <ul>
 *   <li>{@code @DefaultValue} gives defaults to constructor parameters (a field initialiser can't);</li>
 *   <li>{@code Duration} values accept "PT14D", "14d" or "336h" thanks to Boot's converters;</li>
 *   <li>{@code @Validated} + constraints make startup fail fast on bad configuration instead of
 *       failing later at runtime;</li>
 *   <li>relaxed binding: {@code catalog.max-page-size}, {@code CATALOG_MAXPAGESIZE} (env var) and
 *       {@code catalog.maxPageSize} all bind to {@code maxPageSize}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@ConfigurationProperties(prefix = "catalog")
@ConstructorBinding
@Validated
public class CatalogProperties {

    // Constraints go on the FIELDS: Bean Validation validates the finished object (fields/getters),
    // not the constructor parameters, so annotations on the parameters would be silently ignored.
    @NotBlank
    private final String name;

    @Min(1)
    @Max(500)
    private final int maxPageSize;

    private final Duration loanPeriod;
    private final List<String> featuredAuthors;
    private final boolean seed;

    /**
     * Called by Boot's binder with the values from the environment (or the defaults).
     *
     * @param name            display name of the library
     * @param maxPageSize     1..500; only shown on the "about" endpoint (the list is not paged), to show validation
     * @param loanPeriod      how long a loan lasts
     * @param featuredAuthors authors highlighted on the "about" endpoint
     * @param seed            whether {@code CatalogSeeder} inserts sample books on startup
     */
    public CatalogProperties(@DefaultValue("City Library") String name,
                             @DefaultValue("50") int maxPageSize,
                             @DefaultValue("14d") Duration loanPeriod,
                             @DefaultValue({}) List<String> featuredAuthors,
                             @DefaultValue("false") boolean seed) {
        this.name = name;
        this.maxPageSize = maxPageSize;
        this.loanPeriod = loanPeriod;
        this.featuredAuthors = List.copyOf(featuredAuthors);
        this.seed = seed;
    }

    /** @return display name of the library */
    public String getName() {
        return name;
    }

    /** @return maximum page size */
    public int getMaxPageSize() {
        return maxPageSize;
    }

    /** @return loan period */
    public Duration getLoanPeriod() {
        return loanPeriod;
    }

    /** @return featured authors (immutable) */
    public List<String> getFeaturedAuthors() {
        return featuredAuthors;
    }

    /** @return whether sample data is inserted at startup */
    public boolean isSeed() {
        return seed;
    }
}
