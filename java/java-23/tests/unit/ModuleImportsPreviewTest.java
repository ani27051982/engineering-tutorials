package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java23.preview.moduleimports.ModuleImportsExample;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ModuleImportsExample} (JEP 476, PREVIEW in Java 23). That the class compiles
 * at all is the main check; these tests confirm that each simple name resolved to the type the
 * comments promise (for example {@code Date} to {@code java.sql.Date}).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ModuleImportsPreviewTest {

    /** java.util and java.util.stream types came from "import module java.base". */
    @Test
    void groupsWithJavaBaseTypes() {
        Map<Character, List<String>> groups = ModuleImportsExample.groupByInitial(List.of("kiwi", "kale", "lime"));
        assertEquals("{k=[kiwi, kale], l=[lime]}", groups.toString());
        assertEquals("java.util.TreeMap", groups.getClass().getName());
    }

    /** Edge case: an empty input gives an empty map. */
    @Test
    void groupsEmptyInput() {
        assertTrue(ModuleImportsExample.groupByInitial(List.of()).isEmpty());
    }

    /** Duration resolved to java.time.Duration (ISO-8601 toString), not javax.xml.datatype.Duration. */
    @Test
    void durationIsJavaTime() {
        assertEquals("file=b.txt timeout=PT2H", ModuleImportsExample.mixedPackages("a/b.txt", 7200));
    }

    /** Date resolved to java.sql.Date thanks to the single-type import. */
    @Test
    void dateIsJavaSqlDate() {
        assertEquals("java.sql.Date 2000-02-29", ModuleImportsExample.sqlDate("2000-02-29"));
    }

    /** Error path: java.sql.Date.valueOf rejects text that is not yyyy-[m]m-[d]d. */
    @Test
    void sqlDateRejectsBadText() {
        assertThrows(IllegalArgumentException.class, () -> ModuleImportsExample.sqlDate("17/09/2024"));
    }

    /** What "import module java.sql" brings in, read from the module descriptor. */
    @Test
    void exportedPackagesOfJavaSql() {
        assertEquals(List.of("java.sql", "javax.sql"), ModuleImportsExample.exportedPackages("java.sql"));
        assertTrue(ModuleImportsExample.exportedPackages("java.base").contains("java.util.stream"));
    }

    /** Error path: asking for a module that is not in the boot layer. */
    @Test
    void unknownModuleIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> ModuleImportsExample.exportedPackages("no.such.module"));
    }
}
