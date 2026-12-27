package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java9.flow.FlowExample;
import com.tutorials.java9.streams.StreamAdditionsExample;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.lang.model.SourceVersion;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 2: named tests that pin Java 9 behaviour which is easy to break or
 * easy to misremember. Each name says what it guards, so a failure reads like a sentence.
 *
 * <p>Several of these are behaviour changes for code moving from Java 8 (for example the
 * default keystore type and the iteration order of Set.of), so they double as upgrade notes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    @Test
    void listOfRejectsNullElements() {
        assertThrows(NullPointerException.class, () -> List.of("a", null));
    }

    @Test
    void listOfContainsNullThrowsInsteadOfReturningFalse() {
        // ArrayList.contains(null) is false; the immutable collections are null-hostile even here.
        assertThrows(NullPointerException.class, () -> List.of("a").contains(null));
        assertFalse(new ArrayList<>(List.of("a")).contains(null));
    }

    @Test
    void setOfRejectsDuplicatesButCollectorsToSetDoesNot() {
        assertThrows(IllegalArgumentException.class, () -> Set.of(1, 1));
        assertEquals(1, Stream.of(1, 1).collect(Collectors.toSet()).size());
    }

    @Test
    void mapOfSupportsAtMostTenPairsThenOfEntries() throws Exception {
        // Map.of has overloads for 0..10 pairs; more pairs need Map.ofEntries.
        long ofOverloads = Arrays.stream(Map.class.getMethods()).filter(m -> m.getName().equals("of")).count();
        assertEquals(11, ofOverloads);
    }

    @Test
    void immutableCollectionsAreSerializableAndEqualToMutableOnes() {
        assertEquals(new ArrayList<>(List.of(1, 2)), List.of(1, 2));
        assertTrue(List.of(1) instanceof java.io.Serializable);
    }

    @Test
    void takeWhileStopsAtTheFirstFailureAndIgnoresLaterMatches() {
        assertEquals(List.of(1, 2), Stream.of(1, 2, 9, 3).takeWhile(x -> x < 5).collect(Collectors.toList()));
        assertEquals(List.of(), StreamAdditionsExample.takeWhileBelow30(List.of()));
    }

    @Test
    void streamIterateWithPredicateChecksSeedFirst() {
        assertEquals(0, Stream.iterate(10, x -> x < 5, x -> x + 1).count());
    }

    @Test
    void optionalStreamHasZeroOrOneElement() {
        assertEquals(0, Optional.empty().stream().count());
        assertEquals(1, Optional.of("x").stream().count());
    }

    @Test
    void orTimeoutCompletesExceptionallyWithTimeoutException() {
        CompletableFuture<String> f = new CompletableFuture<String>().orTimeout(10, TimeUnit.MILLISECONDS);
        CompletionException e = assertThrows(CompletionException.class, f::join);
        assertTrue(e.getCause() instanceof TimeoutException);
    }

    @Test
    void defaultKeystoreTypeIsPkcs12SinceJava9() {
        assertEquals("pkcs12", KeyStore.getDefaultType());
    }

    @Test
    void readAllBytesReadsToEndOfStream() throws IOException {
        InputStream in = new ByteArrayInputStream(new byte[70_000]);
        assertEquals(70_000, in.readAllBytes().length);
        assertEquals(0, in.readAllBytes().length);
    }

    @Test
    void arraysMismatchReturnsMinusOneForEqualArrays() {
        assertEquals(-1, Arrays.mismatch(new int[] {1, 2}, new int[] {1, 2}));
        assertEquals(1, Arrays.mismatch(new int[] {1}, new int[] {1, 2})); // proper prefix
    }

    @Test
    void underscoreAloneIsAKeywordSinceJava9() {
        // The compiler's verdict is checked in integration.CompilerChecksIntegrationTest.
        assertFalse(SourceVersion.isKeyword("_", SourceVersion.RELEASE_8));
        assertTrue(SourceVersion.isKeyword("_", SourceVersion.RELEASE_9));
    }

    @Test
    void stringsUseCompactLatin1StorageWithoutVisibleChange() {
        // Compact strings must never change results: length and equality are per char, not per byte.
        String mixed = "abc\u20ac";
        assertEquals(4, mixed.length());
        assertNotEquals("abc", mixed);
    }

    @Test
    void stackWalkerSkipsReflectionFramesByDefault() {
        // JUnit calls this method through reflection, so Method.invoke is on the stack.
        String method = "java.lang.reflect.Method";
        assertFalse(classesOnTheStack(StackWalker.getInstance()).contains(method));
        assertTrue(classesOnTheStack(StackWalker.getInstance(StackWalker.Option.SHOW_REFLECT_FRAMES)).contains(method));
    }

    private static List<String> classesOnTheStack(StackWalker walker) {
        return walker.walk(s -> s.map(StackWalker.StackFrame::getClassName).collect(Collectors.toList()));
    }

    @Test
    void flowDemoPrintsTheSameTextUnderATurkishDefaultLocale() {
        // In Turkish the upper case of "i" is a dotted capital I, so "is" would not become "IS".
        Locale original = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
        try {
            Golden.assertMatches("flow", Golden.capture(FlowExample::demo));
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void processHandleCurrentIsAlive() {
        assertTrue(ProcessHandle.current().isAlive());
        assertTrue(ProcessHandle.current().pid() > 0);
    }
}
