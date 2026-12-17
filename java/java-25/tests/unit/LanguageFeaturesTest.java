package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java25.compactsource.CompactSourceFilesExample;
import com.tutorials.java25.flexibleconstructors.FlexibleConstructorsExample;
import com.tutorials.java25.flexibleconstructors.FlexibleConstructorsExample.Circle;
import com.tutorials.java25.flexibleconstructors.FlexibleConstructorsExample.LegacyCircle;
import com.tutorials.java25.flexibleconstructors.FlexibleConstructorsExample.PositiveRange;
import com.tutorials.java25.flexibleconstructors.FlexibleConstructorsExample.SinglePoint;
import com.tutorials.java25.moduleimports.ModuleImportsExample;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the three Java 25 language features that became standard: compact source files
 * (JEP 512, the parts testable without launching a JVM), module imports (JEP 511) and flexible
 * constructor bodies (JEP 513). One nested class per feature keeps the report readable.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LanguageFeaturesTest {

    /** JEP 512: naming of the implicitly declared class. */
    @Nested
    class CompactSourceFiles {

        @Test
        void implicitClassIsNamedAfterTheFile() {
            assertEquals("Greeting", CompactSourceFilesExample.implicitClassName(Path.of("samples", "compact", "Greeting.java")));
        }

        @Test
        void rejectsNonJavaFiles() {
            assertThrows(IllegalArgumentException.class, () -> CompactSourceFilesExample.implicitClassName(Path.of("notes.txt")));
        }
    }

    /** JEP 511: code compiled with only {@code import module java.base;}. */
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

    /** JEP 513: statements before super(...). */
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
}
