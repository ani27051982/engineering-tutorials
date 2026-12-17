package com.tutorials.springboot3.aot;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Reads {@code catalog/welcome.txt} from the classpath.
 *
 * <p>On the JVM this just works. In a GraalVM native image only resources that were declared at
 * build time are included, so the class imports {@link CatalogRuntimeHints}, which declares the file.
 * {@code @ImportRuntimeHints} is picked up by Spring's AOT processing ({@code mvn spring-boot:process-aot}
 * or the native build).
 *
 * @author Animesh Kumar Dubey
 */
@Component
@ImportRuntimeHints(CatalogRuntimeHints.class)
public class WelcomeText {

    /** Path of the resource, shared with the hints so they can't drift apart. */
    static final String RESOURCE = "catalog/welcome.txt";

    /**
     * @return the welcome text, trimmed
     */
    public String read() {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
