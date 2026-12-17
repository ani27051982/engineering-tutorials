package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.geo.Distance;
import com.tutorials.ridesharing.geo.GeoPoint;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 2 (part): the integer equirectangular distance.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DistanceTest {

    private static double haversine(GeoPoint a, GeoPoint b) {
        double r = 6_371_008.8;
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLon = Math.toRadians(b.lon() - a.lon());
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(a.lat()))
                * Math.cos(Math.toRadians(b.lat())) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(h));
    }

    @Test
    void oneDegreeOfLatitudeIs111195Metres() {
        assertEquals(111_195, Distance.metres(new GeoPoint(0, 0), new GeoPoint(1, 0)));
        assertEquals(1_111, Distance.metres(new GeoPoint(52.52, 13.405), new GeoPoint(52.53, 13.405)));
    }

    @Test
    void longitudeShrinksWithLatitude() {
        long equator = Distance.metres(new GeoPoint(0, 0), new GeoPoint(0, 0.01));
        long berlin = Distance.metres(new GeoPoint(52.52, 13.405), new GeoPoint(52.52, 13.415));
        assertEquals(1_111, equator);
        assertEquals(676, berlin, "cos(52.52 degrees) = 0.608");
        assertEquals(65_536, Distance.cosQ16(0));
        assertEquals(Math.round(Math.cos(Math.toRadians(60)) * 65_536), Distance.cosQ16(60_000_000));
    }

    @Test
    void staysWithinHalfAPercentOfHaversineAcrossACity() {
        // Whole metres: below ~400 m the 1 m truncation dominates, so allow 2 m there.
        GeoPoint centre = new GeoPoint(52.52, 13.405);
        double[][] offsets = {{0.001, 0.001}, {0.02, -0.03}, {-0.05, 0.08}, {0.09, 0.0}, {0.0, -0.12}};
        for (double[] o : offsets) {
            GeoPoint other = new GeoPoint(centre.lat() + o[0], centre.lon() + o[1]);
            double exact = haversine(centre, other);
            long approx = Distance.metres(centre, other);
            assertTrue(Math.abs(approx - exact) <= Math.max(2.0, exact * 0.005), "offset " + o[0] + "," + o[1]);
        }
    }

    @Test
    void takesTheShortWayAroundTheAntimeridian() {
        long d = Distance.metres(new GeoPoint(0, 179.999), new GeoPoint(0, -179.999));
        assertEquals(222, d);
    }

    @Test
    void integerSquareRootIsExact() {
        assertEquals(0, Distance.isqrt(0));
        assertEquals(3, Distance.isqrt(15));
        assertEquals(4, Distance.isqrt(16));
        assertEquals(3_037_000_499L, Distance.isqrt(Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> Distance.isqrt(-1));
    }

    @Test
    void squaredDistanceOrdersLikeDistance() {
        GeoPoint a = new GeoPoint(52.52, 13.405);
        long near = Distance.squaredMetres(a, new GeoPoint(52.521, 13.405));
        long far = Distance.squaredMetres(a, new GeoPoint(52.522, 13.405));
        assertTrue(near < far);
        assertEquals(0, Distance.squaredMetres(a, a));
    }
}
