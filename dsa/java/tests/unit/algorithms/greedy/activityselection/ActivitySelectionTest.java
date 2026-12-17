package unit.algorithms.greedy.activityselection;

import algorithms.greedy.activityselection.ActivitySelection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link ActivitySelection}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ActivitySelectionTest {

    @Test
    void classic() {
        int[][] acts = {{1, 4}, {3, 5}, {0, 6}, {5, 7}, {3, 9}, {5, 9}, {6, 10}, {8, 11}, {8, 12}, {2, 14}, {12, 16}};
        assertEquals(List.of(0, 3, 7, 10), ActivitySelection.activitySelection(acts));
    }

    @Test
    void emptyAndSingle() {
        assertEquals(List.of(), ActivitySelection.activitySelection(new int[][] {}));
        assertEquals(List.of(0), ActivitySelection.activitySelection(new int[][] {{2, 2}}));
    }

    @Test
    @DisplayName("touching activities are compatible")
    void touching() {
        assertEquals(List.of(0, 1, 2), ActivitySelection.activitySelection(new int[][] {{1, 3}, {3, 5}, {5, 7}}));
    }

    @Test
    @DisplayName("ties sort by (finish, start, index) and indices refer to the input")
    void tieBreakAndOriginalIndices() {
        assertEquals(List.of(1, 2), ActivitySelection.activitySelection(new int[][] {{1, 3}, {0, 3}, {3, 3}, {2, 3}}));
        assertEquals(List.of(2, 0), ActivitySelection.activitySelection(new int[][] {{5, 6}, {0, 10}, {1, 2}}));
    }

    @Test
    void negativeTimes() {
        assertEquals(List.of(1, 0), ActivitySelection.activitySelection(new int[][] {{-1, 0}, {-5, -2}}));
    }

    @Test
    void rejectsStartAfterFinish() {
        assertThrows(IllegalArgumentException.class, () -> ActivitySelection.activitySelection(new int[][] {{1, 3}, {4, 2}}));
        assertThrows(IllegalArgumentException.class, () -> ActivitySelection.activitySelection(new int[][] {{1}}));
    }
}
