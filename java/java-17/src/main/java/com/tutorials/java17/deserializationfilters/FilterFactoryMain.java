package com.tutorials.java17.deserializationfilters;

import java.io.ObjectInputFilter;
import java.util.Date;

/**
 * Entry point for a CHILD JVM that installs a JVM-wide filter factory (allowed only once per JVM,
 * which is why the tests do not do this in the test JVM itself).
 *
 * <p>Usage: {@code java -cp target/classes ...FilterFactoryMain [api]}. With the argument
 * {@code api} it installs {@link RejectDateFilterFactory} through
 * {@code ObjectInputFilter.Config.setSerialFilterFactory}; without it, it expects the factory to
 * have been configured with {@code -Djdk.serialFilterFactory=...}. Either way it then deserializes a
 * Note (expected: ok) and a Date (expected: rejected) WITHOUT setting any per-stream filter, which
 * proves the factory applies to every stream.
 *
 * @author Animesh Kumar Dubey
 */
public final class FilterFactoryMain {

    private FilterFactoryMain() {
    }

    /**
     * Runs the check and prints one line per object plus a line naming the factory.
     *
     * @param args {@code api} to install the factory programmatically
     */
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("api")) {
            ObjectInputFilter.Config.setSerialFilterFactory(new RejectDateFilterFactory());
            try {
                // A second call is refused: the factory is a once-per-JVM decision.
                ObjectInputFilter.Config.setSerialFilterFactory(new RejectDateFilterFactory());
                System.out.println("second setSerialFilterFactory: accepted");
            } catch (IllegalStateException e) {
                System.out.println("second setSerialFilterFactory: IllegalStateException");
            }
        }
        System.out.println("factory: " + ObjectInputFilter.Config.getSerialFilterFactory().getClass().getSimpleName());
        System.out.println("Note -> " + DeserializationFiltersExample.readWith(
                DeserializationFiltersExample.serialize(new DeserializationFiltersExample.Note("n")), null));
        System.out.println("Date -> " + DeserializationFiltersExample.readWith(
                DeserializationFiltersExample.serialize(new Date(0)), null));
    }
}
