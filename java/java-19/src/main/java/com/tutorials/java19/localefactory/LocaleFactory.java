package com.tutorials.java19.localefactory;

import java.io.PrintStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * New in Java 19 (Standard, API): {@link Locale#of} factories replace the deprecated
 * {@code Locale} constructors, and {@link DateTimeFormatter#ofLocalizedPattern} formats from a
 * "skeleton" in the conventions of a locale.
 *
 * <p>{@code new Locale("en", "US")} was the only way to build a locale from parts. Java 19
 * deprecates the three constructors in favour of {@code Locale.of(language)},
 * {@code Locale.of(language, country)} and {@code Locale.of(language, country, variant)},
 * which may return cached instances. (Alternatives that were already there: the
 * {@code Locale.US} style constants, {@code Locale.forLanguageTag("en-US")} and
 * {@code new Locale.Builder()}.)
 *
 * <p>{@code DateTimeFormatter.ofLocalizedPattern("yMMMd")} takes a <em>skeleton</em>: which
 * fields to show and roughly how long, not their order or punctuation. The locale's CLDR data
 * decides the final pattern ("Jan 15, 2023" in the US, "15 janv. 2023" in France). Use
 * {@code withLocale} to choose the locale explicitly, as done here, so output does not depend on
 * the machine's default locale.
 *
 * @author Animesh Kumar Dubey
 */
public final class LocaleFactory {

    private LocaleFactory() {
    }

    /** Builds a locale from language and country with the Java 19 factory. */
    public static Locale of(String language, String country) {
        return Locale.of(language, country);
    }

    /** The deprecated constructor, kept to show that it builds an equal locale. */
    @SuppressWarnings("deprecation")
    public static Locale oldStyle(String language, String country) {
        return new Locale(language, country);
    }

    /** Formats {@code date} with a skeleton in the conventions of {@code locale}. */
    public static String format(LocalDate date, String skeleton, Locale locale) {
        return DateTimeFormatter.ofLocalizedPattern(skeleton).withLocale(locale).format(date);
    }

    /** Prints the walkthrough (numeric skeletons only, whose output is stable across CLDR versions). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 19, API] Locale.of(...) + DateTimeFormatter.ofLocalizedPattern(skeleton)");
        Locale us = of("en", "US");
        out.println("Locale.of(\"en\", \"US\") = " + us + ", language tag " + us.toLanguageTag());
        out.println("equals new Locale(\"en\", \"US\") = " + us.equals(oldStyle("en", "US")));
        out.println("Locale.of(\"de\") = " + Locale.of("de") + ", Locale.of(\"ja\", \"JP\", \"JP\") = " + Locale.of("ja", "JP", "JP"));
        out.println("case is normalised: Locale.of(\"EN\", \"gb\") = " + of("EN", "gb"));
        LocalDate date = LocalDate.of(2022, 9, 20);
        out.println("skeleton yMd for en-US = " + format(date, "yMd", Locale.US));
        out.println("skeleton yMd for de-DE = " + format(date, "yMd", Locale.GERMANY));
        try {
            DateTimeFormatter.ofLocalizedPattern("not a skeleton");
        } catch (IllegalArgumentException e) {
            out.println("invalid skeleton -> IllegalArgumentException");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
