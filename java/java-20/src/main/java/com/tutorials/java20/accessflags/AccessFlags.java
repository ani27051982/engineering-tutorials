package com.tutorials.java20.accessflags;

import java.io.PrintStream;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.ClassFileFormatVersion;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * New in Java 20 (Standard, API): {@link AccessFlag} and {@link ClassFileFormatVersion} in
 * {@code java.lang.reflect}.
 *
 * <p>Reflection always reported modifiers as an {@code int} bit mask decoded with
 * {@link Modifier}. That mask mixes up flags that share a bit in different places: bit
 * {@code 0x0040} means {@code volatile} on a field but "bridge method" on a method, and
 * {@code 0x0080} is {@code transient} on a field but "varargs" on a method;
 * {@code Modifier.toString} cannot tell them apart, and flags that are not Java keywords
 * (SYNTHETIC, BRIDGE, MANDATED...) have no {@code Modifier} method at all. Java 20 adds:
 * <ul>
 *   <li>{@link AccessFlag}: one enum constant per JVM access flag, each knowing its
 *       {@code mask()}, whether it is a source-level modifier and the
 *       {@link AccessFlag.Location}s where it may appear;</li>
 *   <li>{@code Class.accessFlags()}, {@code Member.accessFlags()} (fields, methods,
 *       constructors), {@code Parameter.accessFlags()}, returning a {@code Set<AccessFlag>};</li>
 *   <li>{@code AccessFlag.maskToAccessFlags(mask, location)}: decode a raw mask correctly for
 *       one location;</li>
 *   <li>{@link ClassFileFormatVersion}: one constant per class-file version
 *       ({@code RELEASE_0} ... {@code RELEASE_20}), with {@code major()},
 *       {@code fromMajor(int)} and {@code latest()}.</li>
 * </ul>
 * Useful for tools that read class files or generate code (frameworks, linters, bytecode
 * libraries).
 *
 * @author Animesh Kumar Dubey
 */
public final class AccessFlags {

    /** A small class with flags worth decoding: public, static nested, final field, varargs. */
    public static final class Sample {
        /** A constant: public static final. */
        public static final int LIMIT = 3;

        /** A field whose flag bit (0x0040) means "bridge" on a method. */
        public volatile int counter;

        /** A varargs method: its flag bit (0x0080) means "transient" on a field. */
        public static int sum(int... values) {
            int total = 0;
            for (int value : values) {
                total += value;
            }
            return total;
        }
    }

    private AccessFlags() {
    }

    /** Flag names of a set, sorted, so printing is deterministic (the set is unordered). */
    public static Set<String> names(Set<AccessFlag> flags) {
        return flags.stream().map(AccessFlag::name).collect(Collectors.toCollection(TreeSet::new));
    }

    /** Access flags of a class (new {@code Class.accessFlags()}). */
    public static Set<String> classFlags(Class<?> type) {
        return names(type.accessFlags());
    }

    /** Access flags of the varargs method {@link Sample#sum(int...)}. */
    public static Set<String> varargsMethodFlags() throws NoSuchMethodException {
        Method sum = Sample.class.getMethod("sum", int[].class);
        return names(sum.accessFlags());
    }

    /** Access flags of the volatile field {@link Sample#counter}. */
    public static Set<String> volatileFieldFlags() throws NoSuchFieldException {
        return names(Sample.class.getField("counter").accessFlags());
    }

    /**
     * The same raw bits decoded for two locations: 0x0080 is TRANSIENT on a field and VARARGS
     * on a method. {@code Modifier.toString} can only print "transient" for both.
     */
    public static List<String> sameBitTwoMeanings() {
        int mask = 0x0080;
        return List.of(
                "FIELD: " + names(AccessFlag.maskToAccessFlags(mask, AccessFlag.Location.FIELD)),
                "METHOD: " + names(AccessFlag.maskToAccessFlags(mask, AccessFlag.Location.METHOD)),
                "Modifier.toString: " + Modifier.toString(mask));
    }

    /** A mask bit that is not allowed at a location is rejected with IllegalArgumentException. */
    public static String invalidMaskForLocation() {
        try {
            // 0x0100 is NATIVE, a method-only flag; no class flag uses that bit.
            AccessFlag.maskToAccessFlags(0x0100, AccessFlag.Location.CLASS);
            return "accepted?!";
        } catch (IllegalArgumentException e) {
            return "IllegalArgumentException";
        }
    }

    /** Class-file major version of a release, e.g. 64 for Java 20. */
    public static int majorOf(ClassFileFormatVersion version) {
        return version.major();
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 20, API] java.lang.reflect.AccessFlag + ClassFileFormatVersion");
        try {
            out.println("Sample class flags   = " + classFlags(Sample.class));
            out.println("Sample.sum(int...)   = " + varargsMethodFlags());
            out.println("Sample.counter field = " + volatileFieldFlags());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        out.println("interface Runnable   = " + classFlags(Runnable.class));
        sameBitTwoMeanings().forEach(line -> out.println("mask 0x0080 as " + line));
        out.println("STATIC is a source modifier = " + AccessFlag.STATIC.sourceModifier()
                + ", SYNTHETIC is = " + AccessFlag.SYNTHETIC.sourceModifier());
        // locations() is an unordered Set: sort the names for stable output.
        out.println("VARARGS may appear on " + new TreeSet<>(AccessFlag.VARARGS.locations().stream()
                .map(AccessFlag.Location::name).toList()));
        out.println("mask 0x0100 (NATIVE) on a class -> " + invalidMaskForLocation());
        out.println("RELEASE_20.major() = " + majorOf(ClassFileFormatVersion.RELEASE_20)
                + ", RELEASE_8.major() = " + majorOf(ClassFileFormatVersion.RELEASE_8));
        out.println("fromMajor(61) = " + ClassFileFormatVersion.fromMajor(61));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
