package regression;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java14.currency.AccountingCurrencyExample;
import com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample;
import com.tutorials.java14.jfrstreaming.EventStreamingExample;
import com.tutorials.java14.jfrstreaming.EventStreamingExample.Order;
import com.tutorials.java14.removals.RemovalsExample;
import com.tutorials.java14.serial.SerialAnnotationExample;
import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Regression suite, part 2: named tests that pin behaviour which is easy to break, or which
 * Java 14 introduced or changed. Each test name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** Standard javac options for this release (no preview flag). */
    private static final String[] STANDARD = {"--release", "14"};

    /** Switch expressions are standard: yield compiles without --enable-preview. */
    @Test
    void switchExpressionsNeedNoPreviewFlagSinceJava14() {
        String source = "public class Snippet { int f(String s) { return switch (s) { case \"a\": yield 1; default: yield 0; }; } }";
        assertTrue(InMemoryCompiler.errors("Snippet", source, STANDARD).isEmpty());
    }

    /** yield is restricted: calling a method named yield needs a qualifier. */
    @Test
    void unqualifiedCallToMethodNamedYieldIsRejected() {
        String bad = "public class Snippet { void yield(int x) {} void f() { yield(1); } }";
        String good = "public class Snippet { void yield(int x) {} void f() { this.yield(1); } }";
        assertFalse(InMemoryCompiler.errors("Snippet", bad, STANDARD).isEmpty());
        assertTrue(InMemoryCompiler.errors("Snippet", good, STANDARD).isEmpty());
    }

    /** JEP 358 wording for an array store, the one case the demo does not show. */
    @Test
    void helpfulMessageForArrayStore() {
        String message = HelpfulNullPointerExample.messageOf(() -> {
            int[] counters = null;
            counters[0] = 1;
        });
        assertTrue(message.startsWith("Cannot store to int array because"), message);
    }

    /** Messages written by code are never replaced by the JVM's explanation. */
    @Test
    void explicitNpeMessageIsNotReplaced() {
        assertEquals("custom", HelpfulNullPointerExample.messageOf(() -> {
            throw new NullPointerException("custom");
        }));
    }

    /** writeBytes declares no checked exception, unlike write(byte[]) which keeps IOException. */
    @Test
    void writeBytesDeclaresNoIOException() throws Exception {
        assertEquals(0, PrintStream.class.getMethod("writeBytes", byte[].class).getExceptionTypes().length);
        assertArrayEquals(new Class<?>[] {IOException.class},
                PrintStream.class.getDeclaredMethod("write", byte[].class).getExceptionTypes());
    }

    /** Without the cf extension, Locale.US keeps the minus sign: existing output did not change. */
    @Test
    void plainUsLocaleStillUsesMinusSign() {
        assertEquals("-$1.00", AccountingCurrencyExample.standard(new BigDecimal("-1"), Locale.US));
    }

    /** %d follows the default locale too: Egyptian Arabic has its own digits, a price must not get them. */
    @Test
    void moneyTextIgnoresTheDefaultLocale() {
        Locale original = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("ar-EG"));
        try {
            assertEquals("19.05 EUR", new SerialAnnotationExample.Money(1905, "EUR").toString());
        } finally {
            Locale.setDefault(original);
        }
    }

    /** The accounting style wraps negatives in parentheses. */
    @Test
    void accountingStyleUsesParentheses() {
        assertEquals("($1.00)", AccountingCurrencyExample.accounting(new BigDecimal("-1"), Locale.US));
    }

    /** The java.util.jar.Pack200 API is gone (JEP 367). */
    @Test
    void pack200ApiIsRemoved() {
        assertTrue(RemovalsExample.pack200ApiRemoved());
    }

    /** RecordingStream delivers events ordered by commit time. */
    @Test
    void recordingStreamDeliversInCommitOrder() {
        List<String> seen = EventStreamingExample.streamOrders(
                List.of(new Order("z", 3), new Order("a", 1), new Order("m", 2)), Duration.ofSeconds(30));
        assertEquals(List.of("z=3", "a=1", "m=2"), seen);
    }
}
