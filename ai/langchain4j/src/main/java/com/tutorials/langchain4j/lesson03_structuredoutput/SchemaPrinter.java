package com.tutorials.langchain4j.lesson03_structuredoutput;

import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.langchain4j.model.chat.request.json.JsonAnyOfSchema;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonNumberSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonReferenceSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import dev.langchain4j.service.output.JsonSchemas;

/**
 * Lesson 03: turns LangChain4j's provider-neutral {@link JsonSchemaElement} tree into plain maps
 * (JSON Schema keywords), so you can read, log or pin exactly what the model is asked to produce.
 * Each provider module does the same conversion into its own wire format.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class SchemaPrinter {

    private SchemaPrinter() {
    }

    /** The schema AiServices derives for a return type (empty for String, enums, primitives). */
    public static Optional<JsonSchema> schemaFor(Type returnType) {
        return JsonSchemas.jsonSchemaFrom(returnType);
    }

    /** Schema of a method's generic return type, e.g. {@code TicketExtractor.extract}. */
    public static Optional<JsonSchema> schemaOfMethod(Class<?> type, String methodName) {
        for (Method m : type.getMethods()) {
            if (m.getName().equals(methodName)) {
                return schemaFor(m.getGenericReturnType());
            }
        }
        throw new IllegalArgumentException("no method " + methodName);
    }

    /** {@code {"name": ..., "schema": {...}}}. */
    public static Map<String, Object> toMap(JsonSchema schema) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", schema.name());
        map.put("schema", toMap(schema.rootElement()));
        return map;
    }

    /** One element, recursively. Unknown element kinds are reported by class name. */
    public static Map<String, Object> toMap(JsonSchemaElement element) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (element instanceof JsonObjectSchema o) {
            map.put("type", "object");
            putDescription(map, o.description());
            Map<String, Object> props = new LinkedHashMap<>();
            o.properties().forEach((k, v) -> props.put(k, toMap(v)));
            map.put("properties", props);
            map.put("required", o.required() == null ? List.of() : o.required());
        } else if (element instanceof JsonArraySchema a) {
            map.put("type", "array");
            putDescription(map, a.description());
            map.put("items", toMap(a.items()));
        } else if (element instanceof JsonEnumSchema e) {
            map.put("type", "string");
            putDescription(map, e.description());
            map.put("enum", e.enumValues());
        } else if (element instanceof JsonStringSchema s) {
            map.put("type", "string");
            putDescription(map, s.description());
        } else if (element instanceof JsonIntegerSchema i) {
            map.put("type", "integer");
            putDescription(map, i.description());
        } else if (element instanceof JsonNumberSchema n) {
            map.put("type", "number");
            putDescription(map, n.description());
        } else if (element instanceof JsonBooleanSchema b) {
            map.put("type", "boolean");
            putDescription(map, b.description());
        } else if (element instanceof JsonReferenceSchema r) {
            map.put("$ref", "#/$defs/" + r.reference());
        } else if (element instanceof JsonAnyOfSchema any) {
            map.put("anyOf", any.anyOf().stream().map(SchemaPrinter::toMap).toList());
        } else {
            map.put("unsupported", element.getClass().getSimpleName());
        }
        return map;
    }

    private static void putDescription(Map<String, Object> map, String description) {
        if (description != null) {
            map.put("description", description);
        }
    }
}
