package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java19.collectionsizing.PresizedCollections;
import com.tutorials.java19.futurestate.FutureStates;
import com.tutorials.java19.localefactory.LocaleFactory;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration of the standard Java 19 APIs: documents are counted in parallel on an executor
 * closed by try-with-resources, finished futures are sorted into successes and failures with
 * {@code state()} / {@code resultNow()} / {@code exceptionNow()}, partial counts are merged into
 * a {@code HashMap.newHashMap} map, and the report header is formatted with {@code Locale.of}
 * and a localized skeleton.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ReportPipelineIntegrationTest {

    private static Callable<Map<String, Integer>> countTask(String document) {
        return () -> {
            if (document.isBlank()) {
                throw new IllegalArgumentException("empty document");
            }
            return PresizedCollections.wordCounts(Arrays.asList(document.split("\\s+")));
        };
    }

    @Test
    void countsWordsAcrossDocumentsAndReportsFailures() {
        List<String> documents = List.of("the quick fox", "the lazy dog", " ", "quick quick");
        List<Future<Map<String, Integer>>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            for (String doc : documents) {
                futures.add(pool.submit(countTask(doc)));
            }
        } // every task is finished here

        Map<String, Integer> total = HashMap.newHashMap(16);
        List<String> problems = new ArrayList<>();
        for (Future<Map<String, Integer>> f : futures) {
            switch (f.state()) {
                case SUCCESS -> f.resultNow().forEach((w, c) -> total.merge(w, c, Integer::sum));
                case FAILED -> problems.add(f.exceptionNow().getMessage());
                default -> throw new AssertionError("unexpected state " + f.state());
            }
        }

        String header = "Report " + LocaleFactory.format(LocalDate.of(2022, 9, 20), "yMd", Locale.of("en", "US"));
        assertEquals("Report 9/20/2022", header);
        assertEquals(Map.of("the", 2, "quick", 3, "fox", 1, "lazy", 1, "dog", 1), new TreeMap<>(total));
        assertEquals(List.of("empty document"), problems);
    }

    @Test
    void describeShowsTheOutcomeOfEveryTask() {
        List<String> outcomes = FutureStates.runAll(List.of(() -> "a", () -> {
            throw new UnsupportedOperationException("nope");
        }));
        assertEquals("SUCCESS a", outcomes.get(0));
        assertTrue(outcomes.get(1).startsWith("FAILED UnsupportedOperationException"));
    }
}
