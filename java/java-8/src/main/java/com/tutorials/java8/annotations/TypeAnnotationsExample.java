package com.tutorials.java8.annotations;

import java.io.PrintStream;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Type annotations (JEP 104 "Annotations on Java Types", Standard in Java 8).
 *
 * <p>Before Java 8 annotations could only go on <em>declarations</em> (a class, a field, a
 * method). Java 8 adds two targets:
 * <ul>
 *   <li>{@link ElementType#TYPE_USE}: any place a type is <em>used</em>: generic arguments
 *       ({@code List<@NonEmpty String>}), array components, casts, {@code throws}, {@code new}.</li>
 *   <li>{@link ElementType#TYPE_PARAMETER}: a type variable declaration ({@code <@Id T>}).</li>
 * </ul>
 * <strong>Why:</strong> pluggable type checkers (the Checker Framework, NullAway, IDE inspections)
 * can then check properties such as "never null" or "already validated" at compile time. The JDK
 * ships no checker; it only stores the annotations. With {@code RUNTIME} retention they are also
 * readable through the new {@link AnnotatedType} reflection API, which is what this class shows.
 *
 * @author Animesh Kumar Dubey
 */
public final class TypeAnnotationsExample {

    private TypeAnnotationsExample() {
    }

    /** A type-use annotation meaning "this value is never null". */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE_USE)
    public @interface NonNull {
    }

    /** A type-use annotation meaning "this text is never empty". */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE_USE)
    public @interface NonEmpty {
    }

    /** A type-parameter annotation. */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE_PARAMETER)
    public @interface Key {
    }

    /** A class whose members use type annotations in the new positions. */
    public static final class Registry<@Key K> {
        /** Annotation on a generic type argument and on the map value type. */
        public Map<@NonNull K, @NonEmpty String> names;

        /**
         * Annotation on the return type and on a parameter's type.
         *
         * @param prefix the prefix
         * @return a non-null list of non-empty strings
         */
        public @NonNull List<@NonEmpty String> withPrefix(@NonNull String prefix) {
            List<String> out = new ArrayList<>();
            out.add(prefix + "x");
            return out;
        }

        /**
         * Annotation in a cast (only visible to compile-time checkers, not to reflection).
         *
         * @param o an object known to be a String
         * @return its length
         */
        public int castLength(Object o) {
            String s = (@NonNull String) o;
            return s.length();
        }
    }

    /**
     * Reads the annotations on {@code Registry.names}: the field type is a parameterized type,
     * whose type arguments are themselves annotated types.
     *
     * @return "argument -> annotations" for each type argument
     * @throws NoSuchFieldException never (the field exists)
     */
    public static List<String> fieldTypeArgumentAnnotations() throws NoSuchFieldException {
        Field f = Registry.class.getField("names");
        AnnotatedParameterizedType mapType = (AnnotatedParameterizedType) f.getAnnotatedType();
        List<String> out = new ArrayList<>();
        for (AnnotatedType arg : mapType.getAnnotatedActualTypeArguments()) {
            out.add(arg.getType().getTypeName() + " -> " + simpleNames(arg));
        }
        return out;
    }

    /**
     * Reads the annotations on the return type, its type argument and the parameter type.
     *
     * @return a description of each annotated type of {@code withPrefix}
     * @throws NoSuchMethodException never (the method exists)
     */
    public static List<String> methodTypeAnnotations() throws NoSuchMethodException {
        Method m = Registry.class.getMethod("withPrefix", String.class);
        List<String> out = new ArrayList<>();
        AnnotatedType ret = m.getAnnotatedReturnType();
        out.add("return " + ret.getType().getTypeName() + " -> " + simpleNames(ret));
        AnnotatedType elem = ((AnnotatedParameterizedType) ret).getAnnotatedActualTypeArguments()[0];
        out.add("  element " + elem.getType().getTypeName() + " -> " + simpleNames(elem));
        AnnotatedType param = m.getAnnotatedParameterTypes()[0];
        out.add("param " + param.getType().getTypeName() + " -> " + simpleNames(param));
        return out;
    }

    /**
     * Reads a TYPE_PARAMETER annotation from the class's type variable.
     *
     * @return the annotations on {@code K}
     */
    public static String typeParameterAnnotations() {
        TypeVariable<?> k = Registry.class.getTypeParameters()[0];
        StringBuilder sb = new StringBuilder(k.getName()).append(" -> [");
        for (java.lang.annotation.Annotation a : k.getAnnotations()) {
            sb.append('@').append(a.annotationType().getSimpleName());
        }
        return sb.append(']').toString();
    }

    /** Lists annotation simple names like "[@NonNull]" so the output does not depend on toString formats. */
    private static String simpleNames(AnnotatedType t) {
        List<String> names = new ArrayList<>();
        for (java.lang.annotation.Annotation a : t.getAnnotations()) {
            names.add("@" + a.annotationType().getSimpleName());
        }
        return names.toString();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Type annotations (JEP 104, Standard in Java 8) ==");
        try {
            out.println("field Map<@NonNull K, @NonEmpty String> names:");
            for (String line : fieldTypeArgumentAnnotations()) {
                out.println("  " + line);
            }
            out.println("method withPrefix:");
            for (String line : methodTypeAnnotations()) {
                out.println("  " + line);
            }
        } catch (ReflectiveOperationException e) {
            out.println("unexpected: " + e);
        }
        out.println("type parameter: " + typeParameterAnnotations());
        out.println("cast annotation compiles and runs: castLength(\"four\") = " + new Registry<String>().castLength("four"));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
