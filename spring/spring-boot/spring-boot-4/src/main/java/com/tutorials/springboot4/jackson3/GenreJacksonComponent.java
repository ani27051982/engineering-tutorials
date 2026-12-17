package com.tutorials.springboot4.jackson3;

import java.util.Locale;

import com.tutorials.springboot4.catalog.Genre;

import org.springframework.boot.jackson.JacksonComponent;

import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;

/**
 * Lower-case JSON for {@link Genre}, registered with Boot's auto-configured {@code JsonMapper}
 * simply by being a {@code @JacksonComponent}.
 *
 * <p>Boot 4 renamed Boot 3's {@code @JsonComponent} to {@link JacksonComponent} (Jackson 3 era).
 * Boot scans the nested {@link ValueSerializer} / {@link ValueDeserializer} classes and adds them
 * to a module of the application's mapper, which is used by Spring MVC, the HTTP service clients
 * and {@code RestTestClient} alike.
 *
 * @author Animesh Kumar Dubey
 */
@JacksonComponent
public class GenreJacksonComponent {

    /** Writes {@code Genre.SOFTWARE} as {@code "software"}. */
    public static class Serializer extends ValueSerializer<Genre> {
        @Override
        public void serialize(Genre value, JsonGenerator gen, SerializationContext ctxt) {
            gen.writeString(value.name().toLowerCase(Locale.ROOT));
        }
    }

    /** Reads any case; unknown names become a 400 "unreadable request" problem. */
    public static class Deserializer extends ValueDeserializer<Genre> {
        @Override
        public Genre deserialize(JsonParser p, DeserializationContext ctxt) {
            String text = p.getString().trim();
            try {
                return Genre.valueOf(text.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return ctxt.reportInputMismatch(Genre.class, "unknown genre '%s'", text);
            }
        }
    }
}
