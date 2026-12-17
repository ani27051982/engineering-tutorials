package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration scenario: count words across several files concurrently.
 *
 * <p>Combines {@code Files.lines} (lazy reading), CompletableFuture (one task per file on a
 * fixed pool, joined with allOf), ConcurrentHashMap.merge (atomic shared counts), LongAdder
 * (a contended total) and Collectors (the final sorted view). The concurrent total must equal a
 * plain sequential stream over the same files.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AsyncWordCountIntegrationTest {

    @TempDir
    Path dir;

    private List<Path> writeFiles() throws IOException {
        Files.write(dir.resolve("a.txt"), Arrays.asList("the quick brown fox", "jumps over the lazy dog"), StandardCharsets.UTF_8);
        Files.write(dir.resolve("b.txt"), Arrays.asList("the dog barks", "the fox runs"), StandardCharsets.UTF_8);
        Files.write(dir.resolve("c.txt"), Arrays.asList("", "lazy afternoon"), StandardCharsets.UTF_8);
        try (Stream<Path> s = Files.list(dir)) {
            return s.sorted().collect(Collectors.toList());
        }
    }

    /** Reads one file's words; IOException becomes UncheckedIOException inside the async task. */
    private static List<String> words(Path file) {
        try (Stream<String> lines = Files.lines(file)) {
            return lines.flatMap(l -> Arrays.stream(l.split("\\s+"))).filter(w -> !w.isEmpty()).collect(Collectors.toList());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void concurrentCountEqualsSequentialCount() throws IOException {
        List<Path> files = writeFiles();
        ConcurrentHashMap<String, Long> counts = new ConcurrentHashMap<>();
        LongAdder total = new LongAdder();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            CompletableFuture<?>[] tasks = files.stream()
                    .map(f -> CompletableFuture.supplyAsync(() -> words(f), pool)
                            .thenAccept(ws -> ws.forEach(w -> {
                                counts.merge(w, 1L, Long::sum);
                                total.increment();
                            })))
                    .toArray(CompletableFuture<?>[]::new);
            CompletableFuture.allOf(tasks).join();
        } finally {
            pool.shutdown();
        }

        Map<String, Long> sequential = files.stream().flatMap(f -> words(f).stream())
                .collect(Collectors.groupingBy(w -> w, TreeMap::new, Collectors.counting()));
        assertEquals(sequential, new TreeMap<>(counts));
        assertEquals(17, total.sum());
        assertEquals(4L, (long) counts.get("the"));
    }

    @Test
    void failureInOneFileSurfacesThroughAllOf() throws IOException {
        List<Path> files = writeFiles();
        Path missing = dir.resolve("missing.txt");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<List<String>> good = CompletableFuture.supplyAsync(() -> words(files.get(0)), pool);
            CompletableFuture<List<String>> bad = CompletableFuture.supplyAsync(() -> words(missing), pool);
            // handle() turns the failure into a value so the report can still be produced.
            String report = good.thenCombine(bad.handle((ws, ex) -> ex == null ? ws.size() : -1),
                    (ws, badCount) -> ws.size() + "/" + badCount).join();
            assertEquals("9/-1", report);
        } finally {
            pool.shutdown();
        }
    }
}
