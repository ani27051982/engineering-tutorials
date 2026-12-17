package regression.algorithms;

import algorithms.sorting.bubblesort.BubbleSort;
import algorithms.sorting.bucketsort.BucketSort;
import algorithms.sorting.countingsort.CountingSort;
import algorithms.sorting.heapsort.HeapSort;
import algorithms.sorting.insertionsort.InsertionSort;
import algorithms.sorting.mergesort.MergeSort;
import algorithms.sorting.quicksort.QuickSort;
import algorithms.sorting.radixsort.RadixSort;
import algorithms.sorting.selectionsort.SelectionSort;
import algorithms.sorting.shellsort.ShellSort;
import algorithms.sorting.timsort.TimSort;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static regression.support.Fixtures.assertJsonEquals;
import static regression.support.Fixtures.ints;

/**
 * Replays {@code algorithms/sorting.json} for the expanded sorting catalogue: the original
 * {@code cases} for the seven new sorts (the four older sorts are covered by
 * {@code SortingFixturesTest}), and {@code extra_cases}, {@code wide_range_cases} and
 * {@code stability_cases} for every sort the fixture lists under {@code algorithms},
 * {@code wide_range_algorithms} and {@code stable_algorithms}. A listed name with no Java
 * implementation fails the test instead of being skipped.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreSortingFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/sorting.json");

    /**
     * A {@code [key, tag]} stability record; it orders by key only, so the comparison sorts
     * never look at the tag.
     *
     * @param key the sort key
     * @param tag shows the original order
     */
    record KeyTag(int key, String tag) implements Comparable<KeyTag> {
        @Override
        public int compareTo(KeyTag other) {
            return Integer.compare(key, other.key);
        }
    }

    /** Every sort by its fixture name (snake_case). */
    private static Map<String, UnaryOperator<List<Integer>>> allSorts() {
        Map<String, UnaryOperator<List<Integer>>> sorts = new LinkedHashMap<>();
        sorts.put("bubble_sort", BubbleSort::bubbleSort);
        sorts.put("selection_sort", SelectionSort::selectionSort);
        sorts.put("insertion_sort", InsertionSort::insertionSort);
        sorts.put("merge_sort", MergeSort::mergeSort);
        sorts.put("quick_sort", QuickSort::quickSort);
        sorts.put("heap_sort", HeapSort::heapSort);
        sorts.put("counting_sort", CountingSort::countingSort);
        sorts.put("radix_sort", RadixSort::radixSort);
        sorts.put("bucket_sort", BucketSort::bucketSort);
        sorts.put("shell_sort", ShellSort::shellSort);
        sorts.put("tim_sort", TimSort::timSort);
        return sorts;
    }

    /** The stable sorts applied to {@code [key, tag]} records, ordering by key only. */
    private static Map<String, UnaryOperator<List<KeyTag>>> stableSorts() {
        Map<String, UnaryOperator<List<KeyTag>>> sorts = new LinkedHashMap<>();
        sorts.put("bubble_sort", BubbleSort::bubbleSort);
        sorts.put("insertion_sort", InsertionSort::insertionSort);
        sorts.put("merge_sort", MergeSort::mergeSort);
        sorts.put("tim_sort", TimSort::timSort);
        sorts.put("counting_sort", records -> CountingSort.countingSortByKey(records, KeyTag::key));
        sorts.put("radix_sort", records -> RadixSort.radixSortByKey(records, KeyTag::key));
        return sorts;
    }

    private static <T> T lookUp(Map<String, T> table, String name) {
        T sort = table.get(name);
        assertNotNull(sort, "the fixture lists " + name + " but no Java implementation is mapped");
        return sort;
    }

    /** One container per listed sort, each with one test per case of {@code key}. */
    private static Stream<DynamicNode> sortCases(String listKey, String casesKey) {
        Map<String, UnaryOperator<List<Integer>>> sorts = allSorts();
        return Fixtures.each(DOC.get(listKey)).map(JsonNode::asText).map(name -> {
            UnaryOperator<List<Integer>> sort = lookUp(sorts, name);
            return DynamicContainer.dynamicContainer(name, Fixtures.each(DOC.get(casesKey)).map(c ->
                    DynamicTest.dynamicTest(casesKey + ": " + name + ": " + c.get("name").asText(), () ->
                            assertJsonEquals(c.get("expected"), sort.apply(ints(c.get("input"))), name))));
        });
    }

    @TestFactory
    Stream<DynamicNode> originalCasesForTheNewSorts() {
        Map<String, UnaryOperator<List<Integer>>> sorts = allSorts();
        return Stream.of("bubble_sort", "selection_sort", "counting_sort", "radix_sort", "bucket_sort", "shell_sort", "tim_sort")
                .map(name -> DynamicContainer.dynamicContainer(name, Fixtures.sortingTests(name, sorts.get(name))));
    }

    @TestFactory
    Stream<DynamicNode> extraCases() {
        return sortCases("algorithms", "extra_cases");
    }

    @TestFactory
    Stream<DynamicNode> wideRangeCases() {
        return sortCases("wide_range_algorithms", "wide_range_cases");
    }

    @TestFactory
    Stream<DynamicNode> stabilityCases() {
        Map<String, UnaryOperator<List<KeyTag>>> sorts = stableSorts();
        return Fixtures.each(DOC.get("stable_algorithms")).map(JsonNode::asText).map(name -> {
            UnaryOperator<List<KeyTag>> sort = lookUp(sorts, name);
            return DynamicContainer.dynamicContainer(name, Fixtures.each(DOC.get("stability_cases")).map(c ->
                    DynamicTest.dynamicTest("stability_cases: " + name + ": " + c.get("name").asText(), () -> {
                        List<KeyTag> records = new ArrayList<>();
                        c.get("records").forEach(r -> records.add(new KeyTag(r.get(0).asInt(), r.get(1).asText())));
                        List<List<Object>> actual = sort.apply(records).stream()
                                .map(r -> List.<Object>of(r.key(), r.tag())).toList();
                        assertJsonEquals(c.get("expected"), actual, name);
                    })));
        });
    }
}
