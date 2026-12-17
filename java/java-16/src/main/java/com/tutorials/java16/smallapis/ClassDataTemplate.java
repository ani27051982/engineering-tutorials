package com.tutorials.java16.smallapis;

import java.lang.constant.ConstantDescs;
import java.lang.invoke.MethodHandles;
import java.util.function.Supplier;

/**
 * Template whose bytes {@link SmallApisExample} defines as a hidden class WITH class data.
 *
 * <p>When this code runs inside the hidden copy, {@code MethodHandles.lookup()} is the hidden
 * class's own lookup, so {@link MethodHandles#classData} returns the object that was attached
 * when the class was defined. In the ordinary (non-hidden) template class there is no class data.
 *
 * @author Animesh Kumar Dubey
 */
final class ClassDataTemplate implements Supplier<String> {

    /** Package-private constructor, called through the hidden class's lookup. */
    ClassDataTemplate() {
    }

    /**
     * Returns the class data attached to the class this code runs in.
     *
     * @return the class data string, or "no class data"
     */
    @Override
    public String get() {
        try {
            // "_" (ConstantDescs.DEFAULT_NAME) is the name the API requires for this lookup.
            String data = MethodHandles.classData(MethodHandles.lookup(), ConstantDescs.DEFAULT_NAME, String.class);
            return data == null ? "no class data" : data;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }
}
