package com.tutorials.springboot3.observability;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Wraps catalogue lookups in a Micrometer {@link Observation}.
 *
 * <p>The Observation API (Micrometer 1.10, Boot 3.0) is "instrument once, get many signals": one
 * {@code observe(...)} call is turned by the registered handlers into a timer metric
 * ({@code /actuator/metrics/catalog.book.lookup}), a tracing span (if Micrometer Tracing is on the
 * classpath) and log correlation. Boot auto-configures the {@link ObservationRegistry} with those handlers.
 *
 * <p>Key values come in two kinds:
 * <ul>
 *   <li><b>low cardinality</b> (few possible values, e.g. {@code outcome=found|missing|failed}): become metric
 *       tags, so they must stay bounded;</li>
 *   <li><b>high cardinality</b> (e.g. the book id): only go to traces, never to metrics, so they
 *       cannot explode the number of time series.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class CatalogObservations {

    /** Observation (and timer metric) name. Dots are converted per monitoring system (e.g. underscores for Prometheus). */
    public static final String LOOKUP = "catalog.book.lookup";

    private final ObservationRegistry registry;

    /**
     * @param registry auto-configured by Boot (tests can pass a {@code TestObservationRegistry})
     */
    public CatalogObservations(ObservationRegistry registry) {
        this.registry = registry;
    }

    /**
     * Runs a lookup inside an observation and tags it with its outcome.
     *
     * @param id     id being looked up (high-cardinality key value)
     * @param lookup the actual query
     * @param <T>    result type
     * @return the lookup's result, unchanged
     */
    public <T> Optional<T> lookup(long id, Supplier<Optional<T>> lookup) {
        Observation observation = Observation.createNotStarted(LOOKUP, registry)
                .contextualName("book-lookup")
                .highCardinalityKeyValue("book.id", String.valueOf(id));
        // observe() starts the observation, opens a scope, runs the supplier, records any exception
        // as an error and stops the observation, even when the supplier throws.
        return observation.observe(() -> {
            String outcome = "failed"; // unless the lookup returns: every sample needs the same tag names
            try {
                Optional<T> result = lookup.get();
                outcome = result.isPresent() ? "found" : "missing";
                return result;
            } finally {
                observation.lowCardinalityKeyValue("outcome", outcome);
            }
        });
    }
}
