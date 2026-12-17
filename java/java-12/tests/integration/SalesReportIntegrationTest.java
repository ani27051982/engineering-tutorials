package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java12.completablefuture.ExceptionallyExample;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A sales report built from several Java 12 APIs working together:
 * regional figures are fetched asynchronously, a failing region falls back to a cached figure
 * with {@code exceptionallyCompose}; {@code Collectors.teeing} computes total and best region in
 * one pass; {@code CompactNumberFormat} formats the numbers; {@code String.indent} and
 * {@code transform} lay the report out; {@code Files.mismatch} compares it with the expected file.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SalesReportIntegrationTest {

    /** One region's sales (a small value class; records are not available in Java 12). */
    static final class Sales {
        final String region;
        final long amount;

        Sales(String region, long amount) {
            this.region = region;
            this.amount = amount;
        }
    }

    /** "Remote" call: the EU service is down. */
    private static CompletableFuture<Sales> fetch(String region) {
        return CompletableFuture.supplyAsync(() -> {
            if (region.equals("EU")) {
                throw new IllegalStateException("EU service down");
            }
            return new Sales(region, region.equals("US") ? 4_200_000L : 950_000L);
        });
    }

    /** Fallback: a cached figure, also asynchronous. */
    private static CompletableFuture<Sales> cached(String region) {
        return CompletableFuture.supplyAsync(() -> new Sales(region + "(cached)", 1_270_000L));
    }

    /** Builds the whole report text. */
    private static String report(List<String> regions) {
        List<CompletableFuture<Sales>> calls = regions.stream()
                .map(region -> fetch(region).exceptionallyCompose(failure -> cached(region)))
                .collect(Collectors.toList());
        List<Sales> sales = calls.stream().map(CompletableFuture::join).collect(Collectors.toList());
        NumberFormat compact = NumberFormat.getCompactNumberInstance(Locale.US, NumberFormat.Style.SHORT);
        compact.setMaximumFractionDigits(1);
        String summary = sales.stream().collect(Collectors.teeing(
                Collectors.summingLong(s -> s.amount),
                Collectors.maxBy(java.util.Comparator.comparingLong(s -> s.amount)),
                (total, best) -> "total: " + compact.format(total) + "\nbest: " + best.orElseThrow().region));
        String lines = sales.stream()
                .map(s -> s.region + " " + compact.format(s.amount))
                .collect(Collectors.joining("\n"));
        return "Sales report\n" + lines.indent(2) + summary.transform(text -> text.indent(0));
    }

    /** The report matches the expected file byte for byte. */
    @Test
    void reportMatchesExpectedFile(@TempDir Path dir) throws Exception {
        Path actual = Files.writeString(dir.resolve("actual.txt"), report(List.of("US", "EU", "IN")));
        Path expected = Files.writeString(dir.resolve("expected.txt"),
                "Sales report\n  US 4.2M\n  EU(cached) 1.3M\n  IN 950K\ntotal: 6.4M\nbest: US\n");
        assertEquals(-1L, Files.mismatch(actual, expected), Files.readString(actual));
    }

    /** The fallback of the example class follows the same pattern. */
    @Test
    void exampleFallbackMatchesPattern() {
        assertEquals("fallback:9", ExceptionallyExample.withFallback(-9).join());
    }
}
