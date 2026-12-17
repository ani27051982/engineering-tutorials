package regression;

import com.tutorials.java14.currency.AccountingCurrencyExample;
import com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample;
import com.tutorials.java14.iostreams.PrintStreamWriteBytesExample;
import com.tutorials.java14.jfrstreaming.EventStreamingExample;
import com.tutorials.java14.jvm.JvmFeaturesExample;
import com.tutorials.java14.removals.RemovalsExample;
import com.tutorials.java14.serial.SerialAnnotationExample;
import com.tutorials.java14.switchexpressions.SwitchExpressionsExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard (non-preview) demo's printed walkthrough must match its
 * golden file, so a change in behaviour (ours or the JDK's) shows up as a readable diff.
 *
 * <p>The three preview demos (records, instanceof patterns, text blocks) have their own class,
 * {@link PreviewGoldenOutputTest}. The helpful-NPE golden file holds the detailed messages because
 * surefire runs with {@code -XX:+ShowCodeDetailsInExceptionMessages}. Regenerate the files with
 * {@code make golden} and review the diff before committing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    /** Standard switch expressions. */
    @Test
    void switchExpressions() {
        Golden.assertMatches("switchexpressions", Golden.capture(SwitchExpressionsExample::demo));
    }

    /** Helpful NullPointerException messages. */
    @Test
    void helpfulNpe() {
        Golden.assertMatches("helpfulnpe", Golden.capture(HelpfulNullPointerExample::demo));
    }

    /** The @Serial annotation. */
    @Test
    void serial() {
        Golden.assertMatches("serial", Golden.capture(SerialAnnotationExample::demo));
    }

    /** PrintStream.writeBytes. */
    @Test
    void printStreamWriteBytes() {
        Golden.assertMatches("iostreams", Golden.capture(PrintStreamWriteBytesExample::demo));
    }

    /** Accounting currency format. */
    @Test
    void accountingCurrency() {
        Golden.assertMatches("currency", Golden.capture(AccountingCurrencyExample::demo));
    }

    /** JFR event streaming. */
    @Test
    void jfrStreaming() {
        Golden.assertMatches("jfrstreaming", Golden.capture(EventStreamingExample::demo));
    }

    /** Pack200 and CMS removals. */
    @Test
    void removals() {
        Golden.assertMatches("removals", Golden.capture(RemovalsExample::demo));
    }

    /** JVM flags of this release. */
    @Test
    void jvmFeatures() {
        Golden.assertMatches("jvm", Golden.capture(JvmFeaturesExample::demo));
    }
}
