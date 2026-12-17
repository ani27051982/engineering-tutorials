package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.geo.BoundingBox;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 1: geohash encoding, decoding and neighbouring cells.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GeohashTest {

    private static final GeoPoint BERLIN = new GeoPoint(52.5200, 13.4050);

    @Test
    void encodesTheWellKnownReferencePoints() {
        // The two examples used in most geohash write-ups.
        assertEquals("u4pruydqqvj", Geohash.encode(new GeoPoint(57.64911, 10.40744), 11));
        assertEquals("ezs42", Geohash.encode(new GeoPoint(42.6, -5.6), 5));
        assertEquals("u33dc0", Geohash.encode(BERLIN, 6));
    }

    @Test
    void longerHashesRefineTheShorterOnes() {
        String twelve = Geohash.encode(BERLIN, 12);
        for (int p = 1; p <= 12; p++) {
            assertEquals(twelve.substring(0, p), Geohash.encode(BERLIN, p), "precision " + p);
        }
    }

    @Test
    void decodedCellContainsThePointAndShrinksFiveBitsPerCharacter() {
        BoundingBox five = Geohash.decode("u33dc");
        BoundingBox six = Geohash.decode("u33dc0");
        assertTrue(five.contains(BERLIN));
        assertTrue(six.contains(BERLIN));
        // 5 bits per character alternate lon/lat: 3+2 or 2+3, so the area shrinks 32x.
        assertEquals(32.0, five.latSpan() * five.lonSpan() / (six.latSpan() * six.lonSpan()), 1e-9);
        assertEquals("u33dc0", Geohash.encode(six.center(), 6));
    }

    @Test
    void cellSizesMatchTheUsualTable() {
        long[] six = Geohash.cellSizeMetres("u33dc0");
        assertEquals(610, six[0], "height at 52.5 degrees north");
        assertEquals(743, six[1], "width shrinks with cos(latitude)");
        long[] five = Geohash.cellSizeMetres("u33dc");
        assertTrue(five[0] > 4_800 && five[0] < 4_950, "precision 5 is about 4.9 km tall");
    }

    @Test
    void eightNeighboursSurroundTheCell() {
        Map<String, String> n = Geohash.neighbours("u33dc0");
        assertEquals(List.of("n", "ne", "e", "se", "s", "sw", "w", "nw"), List.copyOf(n.keySet()));
        assertEquals("u33dc1", n.get("n"));
        assertEquals("u33dc2", n.get("e"));
        assertEquals("u33d9p", n.get("s"));
        assertEquals("u33dbb", n.get("w"));
        BoundingBox c = Geohash.decode("u33dc0");
        assertEquals(c.maxLat(), Geohash.decode(n.get("n")).minLat(), 0.0, "north neighbour shares the edge");
        assertEquals(c.maxLon(), Geohash.decode(n.get("e")).minLon(), 0.0, "east neighbour shares the edge");
        assertEquals(c.minLat(), Geohash.decode(n.get("s")).maxLat(), 0.0);
        assertEquals(c.minLon(), Geohash.decode(n.get("w")).maxLon(), 0.0);
    }

    @Test
    void neighbourAcrossTheAntimeridianWraps() {
        String east = Geohash.encode(new GeoPoint(0.5, 179.99), 5);
        String across = Geohash.neighbour(east, 0, 1).orElseThrow();
        assertEquals(-180.0, Geohash.decode(across).minLon(), 0.0);
    }

    @Test
    void noNeighbourBeyondThePole() {
        String top = Geohash.encode(new GeoPoint(89.99, 0), 4);
        assertTrue(Geohash.neighbour(top, 1, 0).isEmpty());
        assertEquals(5, Geohash.neighbours(top).size(), "only w, e and the three southern cells");
    }

    @Test
    void rejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> Geohash.encode(BERLIN, 0));
        assertThrows(IllegalArgumentException.class, () -> Geohash.encode(BERLIN, 13));
        assertThrows(IllegalArgumentException.class, () -> Geohash.decode(""));
        assertThrows(IllegalArgumentException.class, () -> Geohash.decode("u33a"), "a is not in the alphabet");
        assertThrows(IllegalArgumentException.class, () -> new GeoPoint(91, 0));
        assertThrows(IllegalArgumentException.class, () -> new GeoPoint(0, Double.NaN));
    }
}
