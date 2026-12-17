package regression;

import com.tutorials.java16.dayperiods.DayPeriodsExample;
import com.tutorials.java16.encapsulation.EncapsulationExample;
import com.tutorials.java16.httpclient.HttpClientExample;
import com.tutorials.java16.jvmchanges.JvmChangesExample;
import com.tutorials.java16.patternmatching.PatternMatchingExample;
import com.tutorials.java16.proxies.ProxiesExample;
import com.tutorials.java16.records.RecordsExample;
import com.tutorials.java16.sealedclasses.SealedClassesExample;
import com.tutorials.java16.smallapis.SmallApisExample;
import com.tutorials.java16.streams.StreamsExample;
import com.tutorials.java16.unixsockets.UnixSocketsExample;
import com.tutorials.java16.valuebased.ValueBasedExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every demo's printed walkthrough must match its golden file,
 * so a change in behaviour (ours or the JDK's) shows up as a readable diff.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void records() {
        Golden.assertMatches("records", Golden.capture(RecordsExample::demo));
    }

    @Test
    void patternMatching() {
        Golden.assertMatches("patternmatching", Golden.capture(PatternMatchingExample::demo));
    }

    @Test
    void sealedClasses() {
        Golden.assertMatches("sealedclasses", Golden.capture(SealedClassesExample::demo));
    }

    @Test
    void streams() {
        Golden.assertMatches("streams", Golden.capture(StreamsExample::demo));
    }

    @Test
    void proxies() {
        Golden.assertMatches("proxies", Golden.capture(ProxiesExample::demo));
    }

    @Test
    void dayPeriods() {
        Golden.assertMatches("dayperiods", Golden.capture(DayPeriodsExample::demo));
    }

    @Test
    void unixSockets() {
        Golden.assertMatches("unixsockets", Golden.capture(UnixSocketsExample::demo));
    }

    @Test
    void encapsulation() {
        Golden.assertMatches("encapsulation", Golden.capture(EncapsulationExample::demo));
    }

    @Test
    void valueBased() {
        Golden.assertMatches("valuebased", Golden.capture(ValueBasedExample::demo));
    }

    @Test
    void httpClient() {
        Golden.assertMatches("httpclient", Golden.capture(HttpClientExample::demo));
    }

    @Test
    void smallApis() {
        Golden.assertMatches("smallapis", Golden.capture(SmallApisExample::demo));
    }

    @Test
    void jvmChanges() {
        Golden.assertMatches("jvmchanges", Golden.capture(JvmChangesExample::demo));
    }
}
