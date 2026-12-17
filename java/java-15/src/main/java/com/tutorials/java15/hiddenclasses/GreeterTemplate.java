package com.tutorials.java15.hiddenclasses;

import java.util.function.Supplier;

/**
 * The class whose compiled bytes {@link HiddenClassesExample} feeds to
 * {@code Lookup.defineHiddenClass}.
 *
 * <p>Frameworks normally generate such bytes at run time (a proxy, a lambda, a compiled
 * expression). To keep the lesson readable we let javac produce them and read the
 * {@code GreeterTemplate.class} file back from the class path. A hidden class must live in the
 * same package as the lookup that defines it, which is why this template sits next to the example.
 *
 * @author Animesh Kumar Dubey
 */
final class GreeterTemplate implements Supplier<String> {

    /** Package-private no-arg constructor, found through the hidden class's own lookup. */
    GreeterTemplate() {
    }

    /**
     * Says who is speaking.
     *
     * @return a greeting that reports whether the running class is hidden
     */
    @Override
    public String get() {
        // getClass() is the hidden class when this code runs inside the hidden copy.
        return "hello from a class with isHidden()=" + getClass().isHidden();
    }
}
