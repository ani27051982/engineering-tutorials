package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.index.NearbyDriver;
import com.tutorials.ridesharing.index.SearchResult;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 2: the driver location index and its nearest-k search.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DriverIndexTest {

    /** Inside cell u33dc0, close to its north edge (52.52014). */
    private static final GeoPoint PICKUP = new GeoPoint(52.5200, 13.4050);

    private final DriverIndex index = new DriverIndex(6);

    private static List<String> ids(SearchResult r) {
        return r.drivers().stream().map(NearbyDriver::driverId).toList();
    }

    @Test
    void upsertFilesDriversByCellAndMovesThem() {
        index.upsert("d1", PICKUP);
        assertEquals("u33dc0", index.cellOf("d1").orElseThrow());
        index.upsert("d1", new GeoPoint(52.5210, 13.4050));
        assertEquals("u33dc1", index.cellOf("d1").orElseThrow());
        assertEquals(List.of(), index.driversIn("u33dc0"));
        assertEquals(List.of("d1"), index.driversIn("u33dc1"));
        assertEquals(List.of("d1"), index.driversIn("u33d"), "a prefix is a coarser cell");
        assertEquals(1, index.size());
        index.remove("d1");
        assertEquals(0, index.size());
        assertTrue(index.location("d1").isEmpty());
        index.remove("d1"); // removing twice is harmless
    }

    @Test
    void nearestReturnsClosestFirstWithTiesByDriverId() {
        index.upsert("b", new GeoPoint(52.5190, 13.4050));
        index.upsert("a", new GeoPoint(52.5190, 13.4050));
        index.upsert("c", new GeoPoint(52.5170, 13.4050));
        SearchResult r = index.nearest(PICKUP, 3, id -> true, 5_000);
        assertEquals(List.of("a", "b", "c"), ids(r));
        assertEquals(111, r.drivers().get(0).distanceMetres());
        assertEquals(333, r.drivers().get(2).distanceMetres());
    }

    @Test
    void searchCrossesTheCellEdgeWhenACloserDriverIsThere() {
        index.upsert("same-cell", new GeoPoint(52.5160, 13.4050)); // 444 m, same cell
        index.upsert("next-cell", new GeoPoint(52.5203, 13.4050)); // 33 m, cell to the north
        SearchResult r = index.nearest(PICKUP, 1, id -> true, 5_000);
        assertEquals(List.of("next-cell"), ids(r));
        assertTrue(r.rings() >= 2, "had to look at ring 1 before it could stop");
    }

    @Test
    void filterAndMaximumDistanceApply() {
        index.upsert("busy", new GeoPoint(52.5201, 13.4050));
        index.upsert("free", new GeoPoint(52.5250, 13.4050));
        index.upsert("far", new GeoPoint(52.6000, 13.4050));
        SearchResult r = index.nearest(PICKUP, 5, id -> !id.equals("busy"), 2_000);
        assertEquals(List.of("free"), ids(r));
    }

    @Test
    void fewerDriversThanKReturnsWhatThereIs() {
        index.upsert("only", new GeoPoint(52.5300, 13.4100));
        SearchResult r = index.nearest(PICKUP, 3, id -> true, 3_000);
        assertEquals(List.of("only"), ids(r));
        SearchResult none = new DriverIndex(6).nearest(PICKUP, 1, id -> true, 1_000);
        assertTrue(none.drivers().isEmpty());
    }

    @Test
    void rejectsBadArguments() {
        assertThrows(IllegalArgumentException.class, () -> new DriverIndex(0));
        assertThrows(IllegalArgumentException.class, () -> index.nearest(PICKUP, 0, id -> true, 100));
    }
}
