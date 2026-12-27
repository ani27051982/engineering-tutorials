package com.tutorials.springmvc7.jackson3;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds the single {@link JsonMapper} the application uses, for the server's message converter
 * and for tests.
 *
 * <p>Jackson 3 facts this class relies on (each one is pinned by a regression test):
 * <ul>
 *   <li>{@link JsonMapper} is immutable and built with a builder. There is no
 *       {@code mapper.configure(...)} after construction; use {@code mapper.rebuild()} to derive a
 *       changed copy. That makes a shared mapper thread safe by design.</li>
 *   <li>java.time support is built in (no {@code JavaTimeModule}) and dates are written as ISO
 *       strings by default ({@code WRITE_DATES_AS_TIMESTAMPS} is now off).</li>
 *   <li>{@code MapperFeature.SORT_PROPERTIES_ALPHABETICALLY} is now ON by default: plain classes
 *       are written with their properties in alphabetical order. Records are not affected
 *       (creator properties come first, in declaration order).</li>
 *   <li>{@code FAIL_ON_UNKNOWN_PROPERTIES} was on by default in Jackson 2 and is off in Jackson 3,
 *       so old clients sending extra fields keep working. This API relies on it, so the mapper
 *       says it explicitly.</li>
 *   <li>Spring's {@code Jackson2ObjectMapperBuilder} has no Jackson 3 successor: Spring 7 tells
 *       you to use {@code JsonMapper.builder()} directly, as done here.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogJson {

    /** Built once: JsonMapper is immutable and thread safe, so one instance serves everyone. */
    private static final JsonMapper MAPPER = builder().build();

    private CatalogJson() {
    }

    /**
     * A new builder with the application's settings, for code that needs to add its own.
     *
     * <p>Pitfall this solves: hand a <em>builder</em>, not a finished mapper, to
     * {@code new JacksonJsonHttpMessageConverter(...)}. The builder constructor adds Spring's
     * {@code ProblemDetailJacksonMixin}; the mapper constructor uses the mapper as it is, and
     * problem details then come out as a plain bean: a nested "properties" object, nulls written
     * and fields in alphabetical order (a regression test pins the correct, flat format).
     *
     * @return a fresh builder (builders are mutable: never share one)
     */
    public static JsonMapper.Builder builder() {
        return JsonMapper.builder()
                .addModule(new GenreJacksonModule())
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    /** @return the shared, fully configured mapper */
    public static JsonMapper mapper() {
        return MAPPER;
    }
}
