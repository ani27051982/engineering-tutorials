package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java20.regexnamedgroups.NamedGroups;
import java.util.List;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link NamedGroups}: named-group lookups on {@link MatchResult} (Java 20),
 * the namedGroups() maps and hasMatch(), with normal, edge and error cases.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NamedGroupsTest {

    @Test
    void patternReportsItsGroupNumbersByName() {
        assertEquals(Map.of("day", 3, "month", 2, "year", 1), NamedGroups.groupNumbers(NamedGroups.DATE));
    }

    @Test
    void patternWithoutNamedGroupsHasAnEmptyMap() {
        // Edge case: numbered groups only.
        assertTrue(Pattern.compile("(a)(b)").namedGroups().isEmpty());
    }

    @Test
    void snapshotAnswersByNameAfterTheMatcherMovedOn() {
        MatchResult date = NamedGroups.firstDate("released 2023-03-21, patched 2023-04-18");
        assertEquals("2023", date.group("year"));
        assertEquals("03", date.group("month"));
        assertEquals(9, date.start("year"));
        assertEquals(19, date.end("day"));
        assertEquals("2023/03/21 at [9,19)", NamedGroups.describe(date));
    }

    @Test
    void snapshotWithoutMatchSaysSoThroughHasMatch() {
        MatchResult none = NamedGroups.firstDate("nothing to see");
        assertFalse(none.hasMatch());
        assertEquals("no date", NamedGroups.describe(none));
        // Error path: asking a failed match for a group is still an IllegalStateException.
        assertThrows(IllegalStateException.class, () -> none.group("year"));
    }

    @Test
    void streamOfResultsCanBeReadByName() {
        assertEquals(List.of("a -> 1", "b -> 2"), NamedGroups.pairs("a=1 junk b=2"));
        assertTrue(NamedGroups.pairs("no pairs here").isEmpty());
    }

    @Test
    void unknownGroupNameIsRejected() {
        assertEquals("IllegalArgumentException", NamedGroups.unknownGroup());
    }

    @Test
    void customMatchResultWithoutNamedGroupsThrowsUnsupportedOperation() {
        // The by-name methods are defaults built on namedGroups(), whose default throws.
        MatchResult custom = new MatchResult() {
            @Override public int start() { return 0; }
            @Override public int start(int group) { return 0; }
            @Override public int end() { return 0; }
            @Override public int end(int group) { return 0; }
            @Override public String group() { return ""; }
            @Override public String group(int group) { return ""; }
            @Override public int groupCount() { return 0; }
        };
        assertThrows(UnsupportedOperationException.class, () -> custom.group("year"));
    }
}
