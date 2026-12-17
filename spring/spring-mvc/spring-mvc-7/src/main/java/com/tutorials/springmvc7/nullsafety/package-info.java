/**
 * JSpecify null safety, the Spring 7 way of saying which values may be null.
 *
 * <p>{@code @NullMarked} makes every type in this package non-null unless it is explicitly
 * annotated {@code @Nullable} (JSpecify). Spring Framework 7 annotates its own code the same way,
 * so tools such as NullAway or IntelliJ IDEA can check that we never pass null where Spring does
 * not accept it. The annotation has no runtime effect.
 *
 * @author Animesh Kumar Dubey
 */
@NullMarked
package com.tutorials.springmvc7.nullsafety;

import org.jspecify.annotations.NullMarked;
