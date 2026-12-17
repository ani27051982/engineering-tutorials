package com.tutorials.springboot3.aot;

import com.tutorials.springboot3.catalog.BookResponse;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/**
 * Tells the AOT engine / GraalVM what this app needs at runtime that static analysis can't see.
 *
 * <p>Native images are built under a "closed world" assumption: reflection, resources, proxies and
 * serialization must be declared up front. Spring generates most hints itself (for beans,
 * {@code @RequestBody} types, JPA entities...); a {@link RuntimeHintsRegistrar} covers the rest.
 *
 * @author Animesh Kumar Dubey
 */
public class CatalogRuntimeHints implements RuntimeHintsRegistrar {

    /**
     * @param hints       the hints being collected
     * @param classLoader the class loader in use
     */
    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        // A classpath resource we load by name.
        hints.resources().registerPattern(WelcomeText.RESOURCE);
        // Reflection on the response record (e.g. for a library that inspects it reflectively).
        hints.reflection().registerType(BookResponse.class,
                MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS, MemberCategory.INVOKE_PUBLIC_METHODS);
    }
}
