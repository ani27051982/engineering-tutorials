package integration;

import algorithms.searching.binarysearch.BinarySearch;
import algorithms.sorting.mergesort.MergeSort;
import datastructures.trie.Trie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Trie autocomplete equals the other classic way to answer prefix queries: sort the words once
 * (merge sort lesson), find the first word {@code >= prefix} with lower bound (binary search
 * lesson), and read forward while the words still start with the prefix.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class DatastructuresTrieAutocompleteTest {

    private static String randomWord(Random random) {
        StringBuilder w = new StringBuilder();
        for (int len = random.nextInt(6); len > 0; len--) {
            w.append("abAB".charAt(random.nextInt(4)));
        }
        return w.toString();
    }

    @Test
    @DisplayName("autocomplete equals filtering a sorted word list, before and after deletes")
    void autocompleteMatchesSortedList() {
        Random random = new Random(77);
        Trie trie = new Trie();
        Set<String> words = new LinkedHashSet<>();
        for (int i = 0; i < 300; i++) {
            String w = randomWord(random);
            trie.insert(w);
            words.add(w);
        }
        for (int i = 0; i < 100; i++) {
            String w = randomWord(random);
            trie.delete(w);
            words.remove(w);
        }
        List<String> sorted = MergeSort.mergeSort(new ArrayList<>(words));
        for (int q = 0; q < 200; q++) {
            String prefix = randomWord(random);
            List<String> expected = new ArrayList<>();
            for (int i = BinarySearch.lowerBound(sorted, prefix); i < sorted.size()
                    && sorted.get(i).startsWith(prefix); i++) {
                expected.add(sorted.get(i));
            }
            assertEquals(expected, trie.autocomplete(prefix), "prefix " + prefix);
            assertEquals(expected.size(), trie.countPrefix(prefix));
            assertEquals(!expected.isEmpty(), trie.startsWith(prefix));
        }
    }
}
