package com.tutorials.springboot3.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code catalog.*} settings as an immutable record.
 *
 * <p>Boot 3 binds records (and any class with a single constructor) through the constructor
 * automatically: the {@code @ConstructorBinding} annotation that Boot 2 required is gone from the type
 * level. Constraints on record components land on the generated fields, so {@code @Validated} works.
 * Nested records ({@link Pricing}) map to nested keys ({@code catalog.pricing.base-url}).
 *
 * @param name            library name
 * @param featuredAuthors authors to highlight
 * @param pricing         where the external pricing service lives
 * @param seed            whether sample books are inserted at startup
 * @author Animesh Kumar Dubey
 */
@ConfigurationProperties("catalog")
@Validated
public record CatalogProperties(
        @DefaultValue("City Library") @NotBlank String name,
        @DefaultValue List<String> featuredAuthors,
        @DefaultValue @Valid Pricing pricing,
        @DefaultValue("false") boolean seed) {

    /**
     * Settings of the pricing client.
     *
     * @param baseUrl root URL of the pricing service
     * @param timeout read timeout of each call
     * @param retries not used by the code; shows validation of nested values
     */
    public record Pricing(
            @DefaultValue("http://localhost:8080/fake-pricing") @NotNull URI baseUrl,
            @DefaultValue("2s") Duration timeout,
            @DefaultValue("0") @Min(0) int retries) {
    }
}
