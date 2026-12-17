package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java18.propertiesstore.ReproducibleProperties;
import java.io.StringReader;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ReproducibleProperties}: Java 18 writes keys sorted and lets the date
 * comment be pinned.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ReproduciblePropertiesTest {

    @Test
    void keysAreWrittenInSortedOrder() {
        String stored = ReproducibleProperties.store(ReproducibleProperties.sample(), null);
        List<String> keys = stored.lines().filter(l -> !l.startsWith("#")).map(l -> l.substring(0, l.indexOf('='))).toList();
        assertEquals(List.of("app.name", "cache.size", "db.url", "server.port"), keys);
    }

    @Test
    void headerIsTheFirstCommentAndDateTheSecond() {
        String stored = ReproducibleProperties.store(ReproducibleProperties.sample(), "hdr");
        assertTrue(stored.startsWith("#hdr\n#"));
        assertTrue(ReproducibleProperties.dateComment(stored).startsWith("#"));
    }

    @Test
    void withoutDateCommentRemovesOnlyThatLine() {
        String stored = ReproducibleProperties.store(ReproducibleProperties.sample(), "hdr");
        String trimmed = ReproducibleProperties.withoutDateComment(stored);
        assertEquals(stored.lines().count() - 1, trimmed.lines().count());
        assertTrue(trimmed.startsWith("#hdr\napp.name=tutorial\n"));
    }

    @Test
    void storedTextLoadsBackToEqualProperties() throws Exception {
        Properties original = ReproducibleProperties.sample();
        Properties loaded = new Properties();
        loaded.load(new StringReader(ReproducibleProperties.store(original, "x")));
        assertEquals(original, loaded);
    }

    @Test
    void emptyPropertiesStoreOnlyComments() {
        String stored = ReproducibleProperties.store(new Properties(), null);
        assertTrue(stored.lines().allMatch(l -> l.startsWith("#")));
    }
}
