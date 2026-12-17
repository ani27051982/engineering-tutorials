package unit.algorithms.searching.ternarysearch;

import algorithms.searching.ternarysearch.TernarySearch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link TernarySearch}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TernarySearchTest {

    @Test
    void smallLists() {
        assertEquals(0, TernarySearch.ternarySearch(List.of(9)));
        assertEquals(1, TernarySearch.ternarySearch(List.of(1, 2)));
        assertEquals(0, TernarySearch.ternarySearch(List.of(2, 1)));
        assertEquals(1, TernarySearch.ternarySearch(List.of(1, 3, 2)));
    }

    @Test
    void monotoneListsQualify() {
        assertEquals(9, TernarySearch.ternarySearch(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)));
        assertEquals(0, TernarySearch.ternarySearch(List.of(10, 9, 8, 7, 6, 5, 4, 3, 2, 1)));
    }

    @Test
    @DisplayName("finds the peak at every position of every length up to 40")
    void peakAtEveryPosition() {
        for (int n = 1; n <= 40; n++) {
            for (int peak = 0; peak < n; peak++) {
                List<Integer> data = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    data.add(i <= peak ? i : 2 * peak - i); // rises to the peak, then falls
                }
                assertEquals(peak, TernarySearch.ternarySearch(data), "n " + n + " peak " + peak);
            }
        }
    }

    @Test
    @DisplayName("plateaus break the precondition: deterministic but not necessarily the maximum")
    void plateauIsNotDetected() {
        assertEquals(0, TernarySearch.ternarySearch(List.of(0, 0, 0, 0, 0, 0, 0, 9, 0)));
    }

    @Test
    void emptyListHasNoMaximum() {
        assertThrows(NoSuchElementException.class, () -> TernarySearch.ternarySearch(List.<Integer>of()));
    }
}
