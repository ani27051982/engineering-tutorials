package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.classfile.ClassFile;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Gatherers;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2b: named tests pinning behaviour of the Java 23 PREVIEW features that is
 * subtle or that changed between previews. Runs only on JDK 23 with {@code --enable-preview}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    /** JEP 455: int to byte matches only within -128..127 (no silent wrap like a cast). */
    @Test
    void primitiveInstanceofNeverTruncates() {
        int big = 200;
        assertFalse(big instanceof byte);
        assertEquals(-56, (byte) big);                       // the cast still wraps, as always
        int small = -5;
        assertTrue(small instanceof byte b && b == -5);
    }

    /** JEP 455: long to double is exact only while the value fits the 53-bit significand. */
    @Test
    void longToDoubleExactnessFollowsTheSignificand() {
        long fits = 1L << 53;
        long tooPrecise = (1L << 53) + 1;
        assertTrue(fits instanceof double);
        assertFalse(tooPrecise instanceof double);
    }

    /** JEP 455: a boolean switch with both constants needs no default branch. */
    @Test
    void booleanSwitchIsExhaustiveWithTwoConstants() {
        boolean flag = Boolean.parseBoolean("true");
        int result = switch (flag) {
            case true -> 1;
            case false -> 0;
        };
        assertEquals(1, result);
    }

    /** JEP 481: a lambda that throws nothing makes Carrier.call throw nothing checked. */
    @Test
    void scopedValueCallNeedsNoCatchForUncheckedLambda() {
        ScopedValue<Integer> answer = ScopedValue.newInstance();
        // Compiles without try/catch only since the third preview (CallableOp).
        int value = ScopedValue.where(answer, 41).call(() -> answer.get() + 1);
        assertEquals(42, value);
        assertFalse(answer.isBound());
    }

    /** JEP 481: the Supplier shortcuts went in 23; runWhere and callWhere stayed until 24. */
    @Test
    void scopedValueSupplierShortcutsAreGoneButCallWhereStays() throws NoSuchMethodException {
        assertThrows(NoSuchMethodException.class,
                () -> ScopedValue.class.getMethod("getWhere", ScopedValue.class, Object.class, Supplier.class));
        assertThrows(NoSuchMethodException.class,
                () -> ScopedValue.Carrier.class.getMethod("get", Supplier.class));
        ScopedValue.class.getMethod("callWhere", ScopedValue.class, Object.class, ScopedValue.CallableOp.class);
        ScopedValue.class.getMethod("runWhere", ScopedValue.class, Object.class, Runnable.class);
    }

    /** JEP 473: windowSliding on fewer elements than the window size emits one short window. */
    @Test
    void windowSlidingOnShortInputEmitsOneWindow() {
        assertEquals(List.of(List.of(1, 2)), Stream.of(1, 2).gather(Gatherers.windowSliding(5)).toList());
        assertEquals(List.of(), Stream.<Integer>empty().gather(Gatherers.windowSliding(5)).toList());
    }

    /** JEP 473: fold emits exactly one element, even for an empty stream (the initial value). */
    @Test
    void foldOnEmptyStreamEmitsInitialValue() {
        assertEquals(List.of("start"), Stream.<String>empty()
                .gather(Gatherers.fold(() -> "start", (acc, s) -> acc + s)).toList());
    }

    /** JEP 466: ClassFile.of() targets the running JDK's class-file version (67 for Java 23). */
    @Test
    void classFileApiTargetsCurrentVersion() {
        assertEquals(67, ClassFile.latestMajorVersion());
    }

    /** JEP 466: parsing rejects bytes without the CAFEBABE magic number. */
    @Test
    void classFileParseRejectsBadMagic() {
        assertThrows(IllegalArgumentException.class, () -> ClassFile.of().parse(new byte[16]));
    }
}
