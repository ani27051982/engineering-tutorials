package com.tutorials.java8.optional;

import java.io.PrintStream;
import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/**
 * {@link Optional} (JEP 109, Standard in Java 8): a container that holds either one value or
 * nothing, used as a <em>return type</em> to say "there may be no result".
 *
 * <p><strong>Problem solved:</strong> returning {@code null} for "not found" leaves it to every
 * caller to remember the null check; forgetting it gives a {@link NullPointerException} far away
 * from the cause. {@code Optional} puts the possibility of absence into the type, and its methods
 * ({@code map}, {@code flatMap}, {@code filter}, {@code orElse}, {@code orElseGet},
 * {@code orElseThrow}, {@code ifPresent}) let you handle it without {@code if} chains.
 *
 * <p><strong>Common mistakes</strong> (each shown or tested here):
 * <ul>
 *   <li>{@code Optional.of(null)} throws; use {@code ofNullable} when the value may be null.</li>
 *   <li>{@code get()} on an empty Optional throws {@link NoSuchElementException}; prefer
 *       {@code orElse...}.</li>
 *   <li>{@code orElse(expensive())} always evaluates its argument; use {@code orElseGet(() -> ...)}
 *       for anything costly.</li>
 *   <li>Optional is not meant for fields, method parameters or collections; it is not
 *       {@code Serializable}.</li>
 * </ul>
 * Primitive versions {@link OptionalInt}, {@code OptionalLong}, {@code OptionalDouble} avoid boxing.
 *
 * @author Animesh Kumar Dubey
 */
public final class OptionalExample {

    private OptionalExample() {
    }

    /** A user with an optional nickname, to show nested optionals and flatMap. */
    public static final class User {
        private final String name;
        private final String nickname; // may be null internally; exposed as Optional

        /**
         * Creates a user.
         *
         * @param name the name, never null
         * @param nickname the nickname, or null if the user has none
         */
        public User(String name, String nickname) {
            this.name = name;
            this.nickname = nickname;
        }

        /** @return the name */
        public String getName() {
            return name;
        }

        /** @return the nickname, wrapped: callers cannot forget that it may be missing */
        public Optional<String> getNickname() {
            return Optional.ofNullable(nickname);
        }
    }

    /** In-memory "repository" used by the lookups. */
    private static final Map<Integer, User> USERS = new HashMap<>();

    static {
        USERS.put(1, new User("Ada", "countess"));
        USERS.put(2, new User("Linus", null));
    }

    /**
     * Returns Optional instead of null for "not found".
     *
     * @param id the user id
     * @return the user, or empty if there is no such id
     */
    public static Optional<User> findUser(int id) {
        return Optional.ofNullable(USERS.get(id));
    }

    /**
     * flatMap avoids {@code Optional<Optional<String>>} when the mapping itself returns Optional.
     *
     * @param id the user id
     * @return the nickname in upper case, "(no nickname)" or "(no user)"
     */
    public static String nicknameOf(int id) {
        Optional<User> user = findUser(id);
        if (!user.isPresent()) {
            return "(no user)";
        }
        return user.flatMap(User::getNickname) // Optional<String>, not Optional<Optional<String>>
                .map(String::toUpperCase)
                .orElse("(no nickname)");
    }

    /**
     * filter keeps the value only if it satisfies the predicate.
     *
     * @param port the configured port text, may be null
     * @return the port if it is a number between 1 and 65535, otherwise 8080
     */
    public static int portOrDefault(String port) {
        return Optional.ofNullable(port)
                .filter(p -> p.matches("\\d{1,5}"))
                .map(Integer::parseInt)
                .filter(p -> p >= 1 && p <= 65535)
                .orElse(8080);
    }

    /**
     * Demonstrates that orElse evaluates its argument even when the value is present, while
     * orElseGet does not.
     *
     * @return how many times the expensive default was computed by orElse and by orElseGet
     */
    public static String orElseVersusOrElseGet() {
        AtomicInteger calls = new AtomicInteger();
        Optional<String> present = Optional.of("cached");
        present.orElse(expensiveDefault(calls));          // runs expensiveDefault anyway
        int afterOrElse = calls.get();
        present.orElseGet(() -> expensiveDefault(calls)); // lambda is never invoked
        int afterOrElseGet = calls.get() - afterOrElse;
        return "orElse computed default " + afterOrElse + "x, orElseGet " + afterOrElseGet + "x";
    }

    /** Pretend this is expensive (a database call); it counts its invocations. */
    private static String expensiveDefault(AtomicInteger calls) {
        calls.incrementAndGet();
        return "default";
    }

    /**
     * orElseThrow(Supplier) turns absence into a meaningful exception.
     *
     * @param id the user id
     * @return the user's name
     * @throws IllegalArgumentException if there is no such user
     */
    public static String requireUserName(int id) {
        return findUser(id).map(User::getName)
                .orElseThrow(() -> new IllegalArgumentException("no user with id " + id));
    }

    /**
     * ifPresent runs a side effect only when there is a value.
     *
     * @param id the user id
     * @return a greeting, or empty text when the user does not exist
     */
    public static String greetIfPresent(int id) {
        StringBuilder sb = new StringBuilder();
        findUser(id).ifPresent(u -> sb.append("Hello, ").append(u.getName()));
        return sb.toString();
    }

    /**
     * Streams return Optional/OptionalInt from max, min, findFirst, average...
     *
     * @param values the values
     * @return the maximum, or empty for no values
     */
    public static OptionalInt max(int... values) {
        return IntStream.of(values).max();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Optional (JEP 109, Standard in Java 8) ==");
        out.println("findUser(1) present: " + findUser(1).isPresent() + ", findUser(9) present: " + findUser(9).isPresent());
        out.println("nickname of 1: " + nicknameOf(1));
        out.println("nickname of 2: " + nicknameOf(2));
        out.println("nickname of 9: " + nicknameOf(9));
        out.println("port \"9090\" -> " + portOrDefault("9090") + ", \"abc\" -> " + portOrDefault("abc")
                + ", \"70000\" -> " + portOrDefault("70000") + ", null -> " + portOrDefault(null));
        out.println(orElseVersusOrElseGet());
        try {
            requireUserName(9);
        } catch (IllegalArgumentException e) {
            out.println("orElseThrow: " + e.getMessage());
        }
        out.println("ifPresent(1): '" + greetIfPresent(1) + "', ifPresent(9): '" + greetIfPresent(9) + "'");
        try {
            Optional.of((String) null);
        } catch (NullPointerException e) {
            out.println("Optional.of(null) -> NullPointerException (use ofNullable)");
        }
        try {
            Optional.empty().get();
        } catch (NoSuchElementException e) {
            out.println("Optional.empty().get() -> NoSuchElementException: " + e.getMessage());
        }
        out.println("max(3,9,4) = " + max(3, 9, 4) + ", max() = " + max());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
