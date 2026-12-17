package regression.algorithms;

import algorithms.greedy.activityselection.ActivitySelection;
import algorithms.greedy.fractionalknapsack.FractionalKnapsack;
import algorithms.greedy.huffmancoding.HuffmanCoding;
import algorithms.greedy.huffmancoding.HuffmanCoding.SymbolCode;
import algorithms.greedy.huffmancoding.HuffmanCoding.SymbolFrequency;
import algorithms.greedy.jobsequencing.JobSequencing;
import algorithms.greedy.jobsequencing.JobSequencing.Job;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named regressions for the greedy lessons.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GreedyNamedBugsTest {

    /** Sorting by start time picked the long early activity and only one in total. */
    @Test
    void activitySelectionSortsByFinishNotStart() {
        assertEquals(List.of(1, 2), ActivitySelection.activitySelection(new int[][] {{0, 10}, {1, 2}, {3, 4}}));
    }

    /** A strict {@code >} made touching activities incompatible. */
    @Test
    void touchingActivitiesAreCompatible() {
        assertEquals(List.of(0, 1), ActivitySelection.activitySelection(new int[][] {{1, 3}, {3, 5}}));
    }

    /** Returning positions in the sorted order instead of the original indices. */
    @Test
    void activitySelectionReturnsOriginalIndices() {
        assertEquals(List.of(1, 0), ActivitySelection.activitySelection(new int[][] {{5, 9}, {1, 2}}));
    }

    /** Integer division of the fraction gave 3 instead of 3.333... */
    @Test
    void fractionalKnapsackDoesNotTruncateTheFraction() {
        assertEquals(10.0 / 3, FractionalKnapsack.fractionalKnapsack(new int[] {3}, new int[] {10}, 1), 1e-9);
    }

    /** Ordering the queue by frequency only let the library heap break ties: c must be "0". */
    @Test
    void huffmanLeafTiesWithMergedNode() {
        List<SymbolCode> codes = HuffmanCoding.huffmanCodes(List.of(
                new SymbolFrequency("a", 1), new SymbolFrequency("b", 1), new SymbolFrequency("c", 2)));
        assertEquals(List.of(new SymbolCode("a", "10"), new SymbolCode("b", "11"), new SymbolCode("c", "0")), codes);
    }

    /** A single symbol got the empty code "", which cannot be written to a bit stream. */
    @Test
    void huffmanSingleSymbolGetsZero() {
        assertEquals(List.of(new SymbolCode("only", "0")), HuffmanCoding.huffmanCodes(List.of(new SymbolFrequency("only", 3))));
    }

    /** Using the earliest free slot blocked the tight-deadline job and lost its profit. */
    @Test
    void jobSequencingUsesTheLatestFreeSlot() {
        assertEquals(15, JobSequencing.jobSequencing(List.of(new Job("a", 2, 10), new Job("b", 1, 5))).profit());
    }

    /** A 0-based slot array gave a job with deadline 1 nowhere to go. */
    @Test
    void deadlineOneJobIsScheduled() {
        assertEquals(List.of("a"), JobSequencing.jobSequencing(List.of(new Job("a", 1, 7))).schedule());
    }
}
