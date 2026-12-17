package com.tutorials.springmvc7.versioning;

import java.net.URI;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import org.springframework.web.accept.ApiVersionDeprecationHandler;
import org.springframework.web.accept.ApiVersionStrategy;
import org.springframework.web.accept.DefaultApiVersionStrategy;
import org.springframework.web.accept.SemanticApiVersionParser;
import org.springframework.web.accept.StandardApiVersionDeprecationHandler;

/**
 * The API versioning policy in one place: header name, supported versions, default version and
 * the deprecation of version 1.0.
 *
 * <p>{@code WebConfig.configureApiVersioning} applies these settings to the real application;
 * {@link #strategy()} builds the identical strategy object for standalone MockMvc tests, which
 * have no {@code WebConfig}. Keeping both on the same constants stops them drifting apart.
 *
 * @author Animesh Kumar Dubey
 */
public final class ApiVersions {

    /** Request header that carries the version, e.g. {@code API-Version: 2.0}. */
    public static final String HEADER = "API-Version";

    /** First version of the API, deprecated since {@link #V1_DEPRECATED_ON}. */
    public static final String V1 = "1.0";

    /** Current version: richer book representation. */
    public static final String V2 = "2.0";

    /** Requests without the header are treated as this version (old clients keep working). */
    public static final String DEFAULT = V1;

    /** When 1.0 was deprecated (sent to clients in the RFC 9745 {@code Deprecation} header). */
    public static final ZonedDateTime V1_DEPRECATED_ON = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

    /** When 1.0 stops working (RFC 8594 {@code Sunset} header). */
    public static final ZonedDateTime V1_SUNSET_ON = ZonedDateTime.of(2027, 6, 30, 0, 0, 0, 0, ZoneOffset.UTC);

    /** Where clients can read about the migration (sent as a {@code Link} header). */
    public static final URI MIGRATION_GUIDE = URI.create("https://catalog.example.com/docs/migrate-to-v2");

    private ApiVersions() {
    }

    /**
     * Deprecation handler that adds {@code Deprecation}, {@code Sunset} and {@code Link} headers
     * to every response served for version 1.0. Clients learn about the end of life of the version
     * they use from the responses themselves, without reading release notes.
     *
     * @return the configured handler
     */
    public static ApiVersionDeprecationHandler deprecationHandler() {
        StandardApiVersionDeprecationHandler handler = new StandardApiVersionDeprecationHandler();
        handler.configureVersion(V1)
                .setDeprecationDate(V1_DEPRECATED_ON)
                .setDeprecationLink(MIGRATION_GUIDE)
                .setSunsetDate(V1_SUNSET_ON);
        return handler;
    }

    /**
     * The same strategy {@code WebConfig} configures, for tests that build MockMvc by hand.
     *
     * @return header-based strategy, default 1.0, versions detected from the mappings
     */
    public static ApiVersionStrategy strategy() {
        return new DefaultApiVersionStrategy(
                List.of(request -> request.getHeader(HEADER)), // resolver: read the header
                new SemanticApiVersionParser(),                // "2" and "2.0" mean the same version
                null,                                          // required? null = not required (a default exists)
                DEFAULT,                                       // version used when the header is absent
                true,                                          // detect supported versions from @GetMapping(version=...)
                null,                                          // no extra predicate for supported versions
                deprecationHandler());
    }
}
