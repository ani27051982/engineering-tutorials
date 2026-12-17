package com.tutorials.java10.localeextensions;

import java.io.PrintStream;
import java.text.NumberFormat;
import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.WeekFields;
import java.util.Currency;
import java.util.Locale;

/**
 * Additional Unicode language-tag extensions (JEP 314, Standard in Java 10) and
 * {@code DateTimeFormatter.localizedBy(Locale)} (new API in Java 10).
 *
 * <p>A BCP 47 language tag can carry user preferences after {@code -u-}. Java 7/8 already
 * honoured {@code ca} (calendar) and {@code nu} (numbering system) in some places; Java 10 adds:
 * <ul>
 *   <li>{@code cu}: currency, e.g. {@code en-US-u-cu-eur} formats money in euros;</li>
 *   <li>{@code fw}: first day of the week, e.g. {@code en-US-u-fw-mon};</li>
 *   <li>{@code rg}: region override, e.g. {@code en-US-u-rg-gbzzzz} = American English with
 *       British regional defaults (currency, first day of week);</li>
 *   <li>{@code tz}: time zone, e.g. {@code en-US-u-tz-uslax} = America/Los_Angeles.</li>
 * </ul>
 * {@code Currency.getInstance(Locale)}, {@code NumberFormat}, {@code WeekFields.of(Locale)} and
 * {@code DateTimeFormatter.localizedBy} read them.
 *
 * <p><strong>Problem solved:</strong> a user preference such as "English, but my week starts on
 * Monday and I pay in euros" could not be expressed with one {@link Locale}; applications kept
 * the preferences in separate settings and had to wire them into every formatter.
 *
 * <p>Common mistake: building the locale with {@code new Locale("en", "US")} and expecting the
 * extensions; they are only parsed from a tag ({@code Locale.forLanguageTag}) or set with
 * {@code Locale.Builder.setUnicodeLocaleKeyword}.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnicodeLocaleExtensionsExample {

    private UnicodeLocaleExtensionsExample() {
    }

    /**
     * The currency a locale implies; {@code -u-cu-} overrides the country's currency.
     *
     * @param tag BCP 47 language tag
     * @return the ISO 4217 code
     */
    public static String currencyOf(String tag) {
        return Currency.getInstance(Locale.forLanguageTag(tag)).getCurrencyCode();
    }

    /**
     * The currency a NumberFormat for the tag uses.
     *
     * @param tag BCP 47 language tag
     * @return the formatter's currency code
     */
    public static String numberFormatCurrency(String tag) {
        return NumberFormat.getCurrencyInstance(Locale.forLanguageTag(tag)).getCurrency().getCurrencyCode();
    }

    /**
     * First day of the week for a tag; {@code -u-fw-} and {@code -u-rg-} change it.
     *
     * @param tag BCP 47 language tag
     * @return the first day of the week
     */
    public static DayOfWeek firstDayOfWeek(String tag) {
        return WeekFields.of(Locale.forLanguageTag(tag)).getFirstDayOfWeek();
    }

    /**
     * The zone a formatter picks up from {@code -u-tz-} through Java 10's localizedBy.
     *
     * @param tag BCP 47 language tag
     * @return the formatter's zone, or "(none)"
     */
    public static String zoneOf(String tag) {
        ZoneId zone = DateTimeFormatter.ISO_LOCAL_DATE.localizedBy(Locale.forLanguageTag(tag)).getZone();
        return zone == null ? "(none)" : zone.getId();
    }

    /**
     * The zero digit a formatter uses for {@code -u-nu-} (numbering system), via localizedBy.
     *
     * @param tag BCP 47 language tag
     * @return the zero digit as a Unicode code point label
     */
    public static String zeroDigitOf(String tag) {
        char zero = DateTimeFormatter.ISO_LOCAL_DATE.localizedBy(Locale.forLanguageTag(tag)).getDecimalStyle().getZeroDigit();
        return String.format("U+%04X", (int) zero);
    }

    /**
     * Building the same preferences with Locale.Builder instead of a string tag.
     *
     * @return the resulting tag
     */
    public static String builtWithBuilder() {
        Locale l = new Locale.Builder().setLanguage("en").setRegion("US")
                .setUnicodeLocaleKeyword("fw", "mon")
                .setUnicodeLocaleKeyword("cu", "eur")
                .build();
        return l.toLanguageTag();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Unicode locale extensions cu/fw/rg/tz (JEP 314, Standard in Java 10) ==");
        out.println("currency en-US=" + currencyOf("en-US") + ", en-US-u-cu-eur=" + currencyOf("en-US-u-cu-eur")
                + ", en-US-u-rg-gbzzzz=" + currencyOf("en-US-u-rg-gbzzzz"));
        out.println("NumberFormat currency de-DE-u-cu-usd=" + numberFormatCurrency("de-DE-u-cu-usd"));
        out.println("first day en-US=" + firstDayOfWeek("en-US") + ", en-US-u-fw-mon=" + firstDayOfWeek("en-US-u-fw-mon")
                + ", en-US-u-rg-gbzzzz=" + firstDayOfWeek("en-US-u-rg-gbzzzz"));
        out.println("localizedBy zone en-US=" + zoneOf("en-US") + ", en-US-u-tz-uslax=" + zoneOf("en-US-u-tz-uslax"));
        out.println("localizedBy zero digit en=" + zeroDigitOf("en") + ", en-u-nu-thai=" + zeroDigitOf("en-u-nu-thai"));
        out.println("Locale.Builder with keywords: " + builtWithBuilder());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
