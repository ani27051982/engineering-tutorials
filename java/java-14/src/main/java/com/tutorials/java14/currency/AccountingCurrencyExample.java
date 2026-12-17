package com.tutorials.java14.currency;

import java.io.PrintStream;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;

/**
 * Accounting currency format (Java 14): negative amounts in parentheses, as ledgers print them.
 *
 * <p>Since Java 14 the JDK's CLDR locale data includes the "accounting" currency pattern. It is
 * selected with the Unicode locale extension {@code cf} ("currency format"):
 * {@code Locale.forLanguageTag("en-US-u-cf-account")}. With it,
 * {@code NumberFormat.getCurrencyInstance} formats -3.50 as {@code ($3.50)} instead of
 * {@code -$3.50}. Without the extension nothing changes, so existing output is unaffected.
 *
 * <p>The extension is part of the locale, so it travels everywhere a Locale goes (formatters,
 * {@code String.format} with a locale, and so on) and the code stays free of hand-written
 * "if negative then add parentheses" logic.
 *
 * <p>Status: Standard (locale data/API behaviour, Java 14).
 *
 * @author Animesh Kumar Dubey
 */
public final class AccountingCurrencyExample {

    /** US English with the accounting currency format. */
    public static final Locale US_ACCOUNTING = Locale.forLanguageTag("en-US-u-cf-account");

    private AccountingCurrencyExample() {
    }

    /** Formats an amount in the standard currency style of {@code locale}. */
    public static String standard(BigDecimal amount, Locale locale) {
        return NumberFormat.getCurrencyInstance(locale).format(amount);
    }

    /** Formats an amount in the accounting style: the same locale plus {@code -u-cf-account}. */
    public static String accounting(BigDecimal amount, Locale locale) {
        Locale withAccounting = new Locale.Builder().setLocale(locale)
                .setUnicodeLocaleKeyword("cf", "account") // the "currency format" keyword
                .build();
        return NumberFormat.getCurrencyInstance(withAccounting).format(amount);
    }

    /** Prints the walkthrough; fixed locales, so the output is deterministic. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 14] accounting currency format via the locale extension u-cf-account");
        out.println("locale tag: " + US_ACCOUNTING.toLanguageTag()
                + ", keyword cf = " + US_ACCOUNTING.getUnicodeLocaleType("cf"));
        for (String value : new String[] {"1234.5", "-3.5", "0"}) {
            BigDecimal amount = new BigDecimal(value);
            out.println(value + ": standard=" + standard(amount, Locale.US) + " accounting=" + accounting(amount, Locale.US));
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
