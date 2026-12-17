package com.tutorials.java17.deserializationfilters;

import java.io.ObjectInputFilter;
import java.util.Date;
import java.util.function.BinaryOperator;

/**
 * A JVM-wide deserialization filter factory (JEP 415) that can be installed with
 * {@code -Djdk.serialFilterFactory=com.tutorials.java17.deserializationfilters.RejectDateFilterFactory}.
 *
 * <p>The JVM calls {@link #apply} once when an {@code ObjectInputStream} is created
 * ({@code current} = the JVM-wide filter or null, {@code requested} = null) and again whenever code
 * calls {@code setObjectInputFilter} on the stream ({@code current} = the filter chosen so far,
 * {@code requested} = the new one). Whatever it returns is the stream's effective filter.
 * This factory adds "reject java.util.Date" to every stream, whatever else the stream asks for.
 * The class needs a public no-arg constructor to be usable from the system property.
 *
 * @author Animesh Kumar Dubey
 */
public final class RejectDateFilterFactory implements BinaryOperator<ObjectInputFilter> {

    /** Public no-arg constructor, required by {@code -Djdk.serialFilterFactory}. */
    public RejectDateFilterFactory() {
    }

    /**
     * Combines the stream's filters with a rule that rejects {@link Date}.
     *
     * @param current   filter chosen so far (may be null)
     * @param requested filter requested by the code (may be null)
     * @return the effective filter for the stream
     */
    @Override
    public ObjectInputFilter apply(ObjectInputFilter current, ObjectInputFilter requested) {
        // rejectFilter(predicate, otherStatus): REJECTED when the predicate holds, otherStatus otherwise.
        ObjectInputFilter noDates = ObjectInputFilter.rejectFilter(Date.class::isAssignableFrom,
                ObjectInputFilter.Status.UNDECIDED);
        ObjectInputFilter other = requested != null ? requested : current;
        return other == null ? noDates : ObjectInputFilter.merge(noDates, other);
    }
}
