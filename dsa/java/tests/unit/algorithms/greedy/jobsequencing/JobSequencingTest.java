package unit.algorithms.greedy.jobsequencing;

import algorithms.greedy.jobsequencing.JobSequencing;
import algorithms.greedy.jobsequencing.JobSequencing.Job;
import algorithms.greedy.jobsequencing.JobSequencing.Schedule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link JobSequencing}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JobSequencingTest {

    @Test
    void classic() {
        Schedule s = JobSequencing.jobSequencing(List.of(
                new Job("a", 2, 100), new Job("b", 1, 19), new Job("c", 2, 27), new Job("d", 1, 25), new Job("e", 3, 15)));
        assertEquals(new Schedule(142, 3, List.of("c", "a", "e")), s);
    }

    @Test
    void empty() {
        assertEquals(new Schedule(0, 0, List.of()), JobSequencing.jobSequencing(List.of()));
    }

    @Test
    @DisplayName("each job goes into the latest free slot, keeping early slots for tight deadlines")
    void latestFreeSlot() {
        assertEquals(new Schedule(15, 2, List.of("b", "a")),
                JobSequencing.jobSequencing(List.of(new Job("a", 2, 10), new Job("b", 1, 5))));
    }

    @Test
    void skipsJobsWithNoFreeSlotAndKeepsZeroProfitJobs() {
        assertEquals(new Schedule(9, 1, List.of("a")),
                JobSequencing.jobSequencing(List.of(new Job("a", 1, 9), new Job("b", 1, 3))));
        assertEquals(new Schedule(0, 2, List.of("y", "x")),
                JobSequencing.jobSequencing(List.of(new Job("x", 2, 0), new Job("y", 2, 0))));
    }

    @Test
    void rejectsBadJobs() {
        assertThrows(IllegalArgumentException.class, () -> JobSequencing.jobSequencing(List.of(new Job("a", 0, 5))));
        assertThrows(IllegalArgumentException.class, () -> JobSequencing.jobSequencing(List.of(new Job("a", 1, -5))));
    }
}
