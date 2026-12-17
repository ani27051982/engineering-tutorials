package regression;

import com.tutorials.java11.files.FilesExample;
import com.tutorials.java11.functional.FunctionalAdditionsExample;
import com.tutorials.java11.httpclient.HttpClientExample;
import com.tutorials.java11.iostreams.NullStreamsExample;
import com.tutorials.java11.jfr.FlightRecorderExample;
import com.tutorials.java11.jvm.GarbageCollectorsExample;
import com.tutorials.java11.lambdavar.LambdaVarExample;
import com.tutorials.java11.nestmates.NestmatesExample;
import com.tutorials.java11.removals.RemovalsExample;
import com.tutorials.java11.security.ModernCryptoExample;
import com.tutorials.java11.sourcelaunch.SourceLaunchExample;
import com.tutorials.java11.stringapi.StringApiExample;
import com.tutorials.java11.timeunit.TimeUnitExample;
import com.tutorials.java11.unicode.Unicode10Example;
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

    /** HttpClient demo against the local server. */
    @Test
    void httpClient() {
        Golden.assertMatches("httpclient", Golden.capture(HttpClientExample::demo));
    }

    /** var in lambda parameters. */
    @Test
    void lambdaVar() {
        Golden.assertMatches("lambdavar", Golden.capture(LambdaVarExample::demo));
    }

    /** New String methods. */
    @Test
    void stringApi() {
        Golden.assertMatches("stringapi", Golden.capture(StringApiExample::demo));
    }

    /** Files.readString / writeString / Path.of. */
    @Test
    void files() {
        Golden.assertMatches("files", Golden.capture(FilesExample::demo));
    }

    /** Optional.isEmpty, Predicate.not, toArray(IntFunction), asMatchPredicate. */
    @Test
    void functional() {
        Golden.assertMatches("functional", Golden.capture(FunctionalAdditionsExample::demo));
    }

    /** Null streams, readNBytes, writeBytes. */
    @Test
    void ioStreams() {
        Golden.assertMatches("iostreams", Golden.capture(NullStreamsExample::demo));
    }

    /** Nest-based access control. */
    @Test
    void nestmates() {
        Golden.assertMatches("nestmates", Golden.capture(NestmatesExample::demo));
    }

    /** TimeUnit.convert(Duration). */
    @Test
    void timeUnit() {
        Golden.assertMatches("timeunit", Golden.capture(TimeUnitExample::demo));
    }

    /** Single-file source launch (starts child JVMs). */
    @Test
    void sourceLaunch() {
        Golden.assertMatches("sourcelaunch", Golden.capture(SourceLaunchExample::demo));
    }

    /** X25519/X448, ChaCha20-Poly1305, TLS 1.3. */
    @Test
    void security() {
        Golden.assertMatches("security", Golden.capture(ModernCryptoExample::demo));
    }

    /** Flight Recorder with a custom event. */
    @Test
    void jfr() {
        Golden.assertMatches("jfr", Golden.capture(FlightRecorderExample::demo));
    }

    /** Unicode 10. */
    @Test
    void unicode() {
        Golden.assertMatches("unicode", Golden.capture(Unicode10Example::demo));
    }

    /** Removed and deprecated modules. */
    @Test
    void removals() {
        Golden.assertMatches("removals", Golden.capture(RemovalsExample::demo));
    }

    /** Epsilon versus G1 (starts child JVMs). */
    @Test
    void garbageCollectors() {
        Golden.assertMatches("gc", Golden.capture(GarbageCollectorsExample::demo));
    }
}
