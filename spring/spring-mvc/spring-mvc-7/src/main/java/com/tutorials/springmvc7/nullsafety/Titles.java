package com.tutorials.springmvc7.nullsafety;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

/**
 * Small text helpers whose signatures teach JSpecify, the null-safety annotations Spring
 * Framework 7 adopted (replacing Spring's own {@code org.springframework.lang.Nullable} and the
 * JSR 305 meta-annotations, both deprecated).
 *
 * <p>How to read the signatures (the package is {@code @NullMarked}):
 * <ul>
 *   <li>{@code String title}: never null. Callers must not pass null, and a checker flags it.</li>
 *   <li>{@code @Nullable String subtitle}: may be null; the method must handle it.</li>
 *   <li>{@code List<@Nullable String>}: the list itself is non-null but its ELEMENTS may be
 *       null. JSpecify can express this; the old Spring annotations could not (they had no
 *       notion of type-use on generics, arrays and varargs).</li>
 *   <li>{@code @Nullable String} return type: the caller must check the result.</li>
 * </ul>
 * Nothing here changes runtime behaviour: the annotations are read by tools (NullAway, IDEs,
 * Kotlin) at compile time. Runtime checks such as {@code Objects.requireNonNull} are still needed
 * at trust boundaries.
 *
 * @author Animesh Kumar Dubey
 */
public final class Titles {

    private Titles() {
    }

    /**
     * Builds the title shown to people: "Title: Subtitle", or just "Title".
     *
     * @param title    the main title, never null
     * @param subtitle the subtitle, or {@code null}
     * @return the display title
     */
    public static String displayTitle(String title, @Nullable String subtitle) {
        // The @Nullable parameter forces this branch: a checker would reject subtitle.isBlank()
        // without the null test first.
        if (subtitle == null || subtitle.isBlank()) {
            return title;
        }
        return title + ": " + subtitle;
    }

    /**
     * Returns the first entry that is neither null nor blank.
     *
     * @param candidates values in order of preference; individual elements may be null
     * @return the first usable value, or {@code null} if there is none
     */
    public static @Nullable String firstNonBlank(List<@Nullable String> candidates) {
        for (@Nullable String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Initials of an author list such as "Erich Gamma &amp; Richard Helm" ("EG, RH").
     *
     * <p>Returns {@link Optional} instead of a {@code @Nullable} String: both are valid in a
     * {@code @NullMarked} world; Optional suits return values the caller chains on, @Nullable
     * suits fields and parameters.
     *
     * @param authors the author string, or {@code null}
     * @return the initials, or empty when there is no author
     */
    public static Optional<String> initials(@Nullable String authors) {
        if (authors == null || authors.isBlank()) {
            return Optional.empty();
        }
        List<String> result = new ArrayList<>();
        for (String person : authors.split("\\s*&\\s*")) {
            StringBuilder letters = new StringBuilder();
            // Each word of a name contributes its first letter; "C." in "Robert C. Martin" too.
            Arrays.stream(person.trim().split("\\s+"))
                    .filter(word -> !word.isEmpty())
                    .forEach(word -> letters.append(Character.toUpperCase(word.charAt(0))));
            result.add(letters.toString());
        }
        return Optional.of(String.join(", ", result));
    }

    /**
     * Splits "A &amp; B &amp; C" into individual author names.
     *
     * @param authors the joined author string
     * @return the names in order, never null and without null elements
     */
    public static List<String> splitAuthors(String authors) {
        return Arrays.stream(authors.split("\\s*&\\s*")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    /**
     * Lower-case slug for a title ("Clean Code" to "clean-code").
     *
     * @param title the title
     * @return the slug
     */
    public static String slug(String title) {
        return title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }
}
