package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.preview.flexibleconstructors.FlexibleConstructorsExample;
import com.tutorials.java24.preview.flexibleconstructors.FlexibleConstructorsExample.Circle;
import com.tutorials.java24.preview.flexibleconstructors.FlexibleConstructorsExample.LegacyCircle;
import com.tutorials.java24.preview.flexibleconstructors.FlexibleConstructorsExample.PositiveRange;
import com.tutorials.java24.preview.flexibleconstructors.FlexibleConstructorsExample.SinglePoint;
import com.tutorials.java24.preview.moduleimports.ModuleImportsExample;
import com.tutorials.java24.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java24.preview.primitivepatterns.PrimitivePatternsExample.JsonNumber;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for the three language previews of Java 24 (all need {@code --enable-preview} on
 * JDK 24): module import declarations (JEP 494, second preview), flexible constructor bodies
 * (JEP 492, third preview) and primitive types in patterns (JEP 488, second preview). One nested
 * class per feature keeps the report readable. Module imports and flexible constructor bodies
 * became standard in Java 25; primitive patterns are still a preview there.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LanguagePreviewsTest {

    /** JEP 494 (2nd preview): code compiled with only {@code import module java.base;}. */
    @Nested
    class ModuleImports {

        @Test
        void groupsWordsByLengthInKeyOrder() {
            Map<Integer, List<String>> grouped = ModuleImportsExample.byLength(List.of("bb", "a", "cc", "ddd"));
            assertEquals("{1=[a], 2=[bb, cc], 3=[ddd]}", grouped.toString());
        }

        @Test
        void emptyInputGivesEmptyMap() {
            assertTrue(ModuleImportsExample.byLength(List.of()).isEmpty());
        }

        @Test
        void joinsPathsWithForwardSlashes() {
            assertEquals("a/b/c", ModuleImportsExample.joinPath("a", "b", "c"));
        }

        @Test
        void javaSqlExportsItsTwoPackages() {
            assertEquals(List.of("java.sql", "javax.sql"), ModuleImportsExample.exportedPackages("java.sql"));
        }

        @Test
        void javaSqlBringsJavaXmlAlongTransitively() {
            assertTrue(ModuleImportsExample.transitiveRequires("java.sql").contains("java.xml"));
        }

        @Test
        void unknownModuleIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> ModuleImportsExample.exportedPackages("no.such.module"));
        }
    }

    /** JEP 492 (3rd preview): statements before super(...). */
    @Nested
    class FlexibleConstructors {

        @Test
        void validRangeIsBuilt() {
            PositiveRange range = new PositiveRange(2, 9);
            assertEquals(2, range.low());
            assertEquals(9, range.high());
        }

        @Test
        void nonPositiveLowIsRejectedBeforeSuper() {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new PositiveRange(0, 3));
            assertEquals("low must be positive: 0", e.getMessage());
        }

        @Test
        void reversedBoundsAreRejected() {
            assertThrows(IllegalArgumentException.class, () -> new PositiveRange(5, 4));
        }

        @Test
        void singlePointParsesOnceAndPassesTheValueTwice() {
            assertEquals("[12..12]", new SinglePoint("  12 ").toString());
        }

        @Test
        void singlePointRejectsGarbage() {
            assertThrows(NumberFormatException.class, () -> new SinglePoint("twelve"));
        }

        @Test
        void legacyAssignmentAfterSuperIsSeenAsDefaultValue() {
            assertEquals("circle r=0.0", new LegacyCircle(1.5).descriptionAtConstruction());
        }

        @Test
        void prologueAssignmentIsVisibleToTheSuperclassConstructor() {
            assertEquals("circle r=1.5", new Circle(1.5).descriptionAtConstruction());
        }

        @Test
        void circleValidatesRadius() {
            assertThrows(IllegalArgumentException.class, () -> new Circle(-1));
        }

        @Test
        void demoRuns() {
            assertTrue(support.Golden.capture(FlexibleConstructorsExample::demo).contains("circle r=2.5"));
        }
    }

    /** JEP 488 (2nd preview): exactness at the boundaries is the whole point, so probe them. */
    @Nested
    class PrimitivePatterns {

        @ParameterizedTest
        @CsvSource({"127, byte 127", "-128, byte -128", "128, not a byte", "-129, not a byte", "0, byte 0"})
        void intToByteIsExactOnlyInRange(int value, String expected) {
            assertEquals(expected, PrimitivePatternsExample.asByte(value));
        }

        @Test
        void doubleToIntExactness() {
            assertEquals("int -7", PrimitivePatternsExample.asInt(-7.0));
            assertEquals("not an int", PrimitivePatternsExample.asInt(Double.NaN));
            assertEquals("not an int", PrimitivePatternsExample.asInt(Double.POSITIVE_INFINITY));
            assertEquals("not an int", PrimitivePatternsExample.asInt(-0.0)); // -0.0 would lose its sign
            assertEquals("int 2147483647", PrimitivePatternsExample.asInt(2147483647.0));
            assertEquals("not an int", PrimitivePatternsExample.asInt(2147483648.0));
        }

        @Test
        void switchOnLong() {
            assertEquals("empty", PrimitivePatternsExample.describeSize(0));
            assertEquals("one byte", PrimitivePatternsExample.describeSize(1));
            assertEquals("1023 bytes", PrimitivePatternsExample.describeSize(1023));
            assertEquals("1 KiB", PrimitivePatternsExample.describeSize(1024));
            assertEquals("-5 bytes", PrimitivePatternsExample.describeSize(-5)); // guard n < 1024 holds
        }

        @Test
        void switchOnBoolean() {
            assertEquals("on", PrimitivePatternsExample.onOff(true));
            assertEquals("off", PrimitivePatternsExample.onOff(false));
        }

        @Test
        void recordComponentConvertsExactly() {
            assertEquals("integer 3", PrimitivePatternsExample.jsonKind(new JsonNumber(3.0)));
            assertEquals("decimal 3.1", PrimitivePatternsExample.jsonKind(new JsonNumber(3.1)));
            assertEquals("decimal 1.0E20", PrimitivePatternsExample.jsonKind(new JsonNumber(1e20)));
        }
    }
}
