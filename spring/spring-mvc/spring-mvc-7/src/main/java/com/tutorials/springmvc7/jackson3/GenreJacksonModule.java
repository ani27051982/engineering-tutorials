package com.tutorials.springmvc7.jackson3;

import java.util.Locale;

import com.tutorials.springmvc7.catalog.Genre;

import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.KeyDeserializer;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * A Jackson 3 module that writes {@link Genre} in lower case and reads it case-insensitively.
 *
 * <p>What changed from Jackson 2, visible in this one class:
 * <ul>
 *   <li>Packages: {@code com.fasterxml.jackson.databind} became {@code tools.jackson.databind}
 *       (the annotations, e.g. {@code @JsonProperty}, stay in {@code com.fasterxml.jackson.annotation}).</li>
 *   <li>{@code JsonSerializer} / {@code JsonDeserializer} were renamed {@link ValueSerializer} /
 *       {@link ValueDeserializer}.</li>
 *   <li>{@code SerializerProvider} became {@link SerializationContext}.</li>
 *   <li>The methods no longer declare {@code throws IOException}: Jackson 3 exceptions
 *       ({@code JacksonException}) are unchecked.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public class GenreJacksonModule extends SimpleModule {

    /** Registers the serializer and deserializer for {@link Genre}. */
    public GenreJacksonModule() {
        super("catalog-genre");
        addSerializer(Genre.class, new GenreSerializer());
        addDeserializer(Genre.class, new GenreDeserializer());
        // Map KEYS go through separate (de)serializers: without these two lines a
        // Map<Genre, Long> would still be written as {"SOFTWARE": 3}. Easy to forget.
        addKeySerializer(Genre.class, new GenreKeySerializer());
        addKeyDeserializer(Genre.class, new GenreKeyDeserializer());
    }

    /** Writes {@code Genre.SOFTWARE} as {@code "software"}. */
    static final class GenreSerializer extends ValueSerializer<Genre> {
        @Override
        public void serialize(Genre value, JsonGenerator gen, SerializationContext ctxt) {
            // No IOException in the signature: Jackson 3 wraps I/O problems in unchecked exceptions.
            gen.writeString(value.name().toLowerCase(Locale.ROOT));
        }
    }

    /** Writes a map key: a property NAME, so writeName instead of writeString. */
    static final class GenreKeySerializer extends ValueSerializer<Genre> {
        @Override
        public void serialize(Genre value, JsonGenerator gen, SerializationContext ctxt) {
            gen.writeName(value.name().toLowerCase(Locale.ROOT)); // Jackson 2: writeFieldName
        }
    }

    /** Reads map keys such as {"fiction": 2} back into {@link Genre}. */
    static final class GenreKeyDeserializer extends KeyDeserializer {
        @Override
        public Object deserializeKey(String key, DeserializationContext ctxt) {
            return Genre.valueOf(key.trim().toUpperCase(Locale.ROOT));
        }
    }

    /** Reads "software", "SOFTWARE" or "Software" as {@code Genre.SOFTWARE}. */
    static final class GenreDeserializer extends ValueDeserializer<Genre> {
        @Override
        public Genre deserialize(JsonParser p, DeserializationContext ctxt) {
            String text = p.getString().trim(); // Jackson 3 renamed getText() to getString()
            try {
                return Genre.valueOf(text.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                // reportInputMismatch throws a MismatchedInputException (a JacksonException) that
                // Spring MVC turns into a 400 "Failed to read request".
                return ctxt.reportInputMismatch(Genre.class, "unknown genre '%s'", text);
            }
        }
    }
}
