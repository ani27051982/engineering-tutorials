package regression;

import com.tutorials.java19.collectionsizing.PresizedCollections;
import com.tutorials.java19.futurestate.FutureStates;
import com.tutorials.java19.localefactory.LocaleFactory;
import com.tutorials.java19.numerics.BitsAndNumbers;
import com.tutorials.java19.smallapis.SmallApiAdditions;
import com.tutorials.java19.threadapis.ThreadApis;
import com.tutorials.java19.unicodeandconsole.UnicodeAndConsole;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard demo's printed walkthrough must match its golden
 * file. Preview and incubator demos have their own golden test in {@code regression.preview}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void collectionSizing() {
        Golden.assertMatches("collectionsizing", Golden.capture(PresizedCollections::demo));
    }

    @Test
    void futureState() {
        Golden.assertMatches("futurestate", Golden.capture(FutureStates::demo));
    }

    @Test
    void threadApis() {
        Golden.assertMatches("threadapis", Golden.capture(ThreadApis::demo));
    }

    @Test
    void localeFactory() {
        Golden.assertMatches("localefactory", Golden.capture(LocaleFactory::demo));
    }

    @Test
    void numerics() {
        Golden.assertMatches("numerics", Golden.capture(BitsAndNumbers::demo));
    }

    @Test
    void unicodeAndConsole() {
        Golden.assertMatches("unicodeandconsole", Golden.capture(UnicodeAndConsole::demo));
    }

    @Test
    void smallApis() {
        Golden.assertMatches("smallapis", Golden.capture(SmallApiAdditions::demo));
    }
}
