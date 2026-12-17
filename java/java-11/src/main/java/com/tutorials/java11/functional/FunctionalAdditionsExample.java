package com.tutorials.java11.functional;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Small Java 11 additions that make functional-style code read better:
 * {@code Optional.isEmpty()}, {@code Predicate.not(...)}, {@code Collection.toArray(IntFunction)}
 * and {@code Pattern.asMatchPredicate()}.
 *
 * <ul>
 *   <li>{@code Optional.isEmpty()} is simply {@code !isPresent()}, but reads without the negation.</li>
 *   <li>{@code Predicate.not(p)} negates a predicate, so a method reference can be negated:
 *       {@code filter(not(String::isBlank))} instead of {@code filter(s -> !s.isBlank())}.</li>
 *   <li>{@code collection.toArray(String[]::new)} creates a correctly typed array from a
 *       generator, replacing the {@code toArray(new String[0])} idiom.</li>
 *   <li>{@code Pattern.asMatchPredicate()} tests the WHOLE string ({@code matcher.matches()}),
 *       while the older {@code asPredicate()} (Java 8) tests for a match ANYWHERE ({@code find()}).</li>
 * </ul>
 *
 * <p>Status: Standard (new API in Java 11).
 *
 * @author Animesh Kumar Dubey
 */
public final class FunctionalAdditionsExample {

    private FunctionalAdditionsExample() {
    }

    /** Looks up a user's nickname; empty when there is none. */
    public static Optional<String> nickname(String user) {
        return "ada".equals(user) ? Optional.of("Countess") : Optional.empty();
    }

    /** {@code Optional.isEmpty()}: reads naturally in an if-statement. */
    public static String describeNickname(String user) {
        Optional<String> nick = nickname(user);
        if (nick.isEmpty()) {
            return user + " has no nickname";
        }
        return user + " is called " + nick.get();
    }

    /** {@code Predicate.not}: drop blank lines with a method reference, no lambda needed. */
    public static List<String> nonBlank(List<String> lines) {
        return lines.stream()
                .filter(Predicate.not(String::isBlank))
                .collect(Collectors.toList());
    }

    /** {@code Collection.toArray(IntFunction)}: the generator receives the size it must allocate. */
    public static String[] toArray(Collection<String> values) {
        return values.toArray(String[]::new);
    }

    /** {@code asMatchPredicate()}: whole-string match, e.g. validating that input is all digits. */
    public static List<String> fullyNumeric(List<String> values) {
        Predicate<String> digitsOnly = Pattern.compile("\\d+").asMatchPredicate();
        return values.stream().filter(digitsOnly).collect(Collectors.toList());
    }

    /** {@code asPredicate()} (Java 8) for contrast: true when the pattern occurs anywhere. */
    public static List<String> containsDigits(List<String> values) {
        Predicate<String> anyDigit = Pattern.compile("\\d+").asPredicate();
        return values.stream().filter(anyDigit).collect(Collectors.toList());
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11] Optional.isEmpty, Predicate.not, toArray(IntFunction), asMatchPredicate");
        out.println(describeNickname("ada"));
        out.println(describeNickname("bob"));
        out.println("filter(not(String::isBlank)) on [a, \"\", \"  \", b] = " + nonBlank(List.of("a", "", "  ", "b")));
        String[] array = toArray(List.of("x", "y", "z"));
        out.println("toArray(String[]::new) = " + Arrays.toString(array) + " of type " + array.getClass().getSimpleName());
        List<String> inputs = List.of("123", "12a", "abc", "7");
        out.println("asMatchPredicate(\\d+) keeps " + fullyNumeric(inputs) + " of " + inputs);
        out.println("asPredicate(\\d+)      keeps " + containsDigits(inputs) + " of " + inputs);
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
