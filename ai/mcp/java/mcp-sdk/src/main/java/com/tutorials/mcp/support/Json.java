package com.tutorials.mcp.support;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON helpers shared by the lessons and the tests.
 *
 * <p>{@link #mapper()} is the SDK's own {@link McpJsonMapper} (Jackson 3 under the hood, found
 * through {@code ServiceLoader} in {@code mcp-json-jackson3}). {@link #pretty(Object)} renders any
 * protocol object canonically (keys sorted, indented) so demo output and golden files do not depend
 * on map iteration order.
 *
 * @author Animesh Kumar Dubey
 */
public final class Json {

    private static final JsonMapper CANONICAL = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    private Json() {
    }

    /**
     * The SDK's default JSON mapper.
     *
     * @return the shared {@link McpJsonMapper}
     */
    public static McpJsonMapper mapper() {
        return McpJsonDefaults.getMapper();
    }

    /**
     * Serialises with the SDK mapper (so {@code @JsonProperty} names and null handling match the
     * wire), then re-renders canonically.
     *
     * @param value any protocol object, record, map or list
     * @return canonical, indented JSON
     */
    public static String pretty(Object value) {
        try {
            String wire = mapper().writeValueAsString(value);
            Object plain = CANONICAL.readValue(wire, Object.class);
            return CANONICAL.writeValueAsString(plain);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * Compact wire JSON, exactly as the SDK would send it.
     *
     * @param value any protocol object
     * @return single-line JSON
     */
    public static String compact(Object value) {
        try {
            return mapper().writeValueAsString(value);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * Parses JSON text into plain maps, lists and scalars.
     *
     * @param json JSON text
     * @return the parsed value
     */
    public static Object parse(String json) {
        try {
            return mapper().readValue(json, Object.class);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * Canonical, indented rendering of JSON text.
     *
     * @param json JSON text
     * @return canonical JSON
     */
    public static String prettyJson(String json) {
        return pretty(parse(json));
    }

    /**
     * Converts a value (for example a tool's structured content) into the given type.
     *
     * @param value source value
     * @param type  target type
     * @param <T>   target type
     * @return the converted value
     */
    public static <T> T convert(Object value, Class<T> type) {
        return mapper().convertValue(value, type);
    }
}
