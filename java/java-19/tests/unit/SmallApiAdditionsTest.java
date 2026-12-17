package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java19.smallapis.SmallApiAdditions;
import com.tutorials.java19.smallapis.SmallApiAdditions.Point;
import java.net.InetAddress;
import java.util.Random;
import java.util.random.RandomGeneratorFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SmallApiAdditions}: Objects.toIdentityString, Random.from and
 * HttpClient.Builder.localAddress.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SmallApiAdditionsTest {

    @Test
    void identityStringIgnoresOverriddenToString() {
        Point p = new Point(1, 2);
        String id = SmallApiAdditions.identity(p);
        assertTrue(id.startsWith(Point.class.getName() + "@"), id);
        assertEquals(Integer.toHexString(System.identityHashCode(p)), id.substring(id.indexOf('@') + 1));
    }

    @Test
    void identityStringOfNullThrows() {
        assertThrows(NullPointerException.class, () -> SmallApiAdditions.identity(null));
    }

    @Test
    void randomFromIsReproducibleForTheSameSeed() {
        assertArrayEquals(SmallApiAdditions.legacyInts(7, 10, 1000), SmallApiAdditions.legacyInts(7, 10, 1000));
    }

    @Test
    void randomFromRespectsTheBound() {
        for (int v : SmallApiAdditions.legacyInts(1, 200, 3)) {
            assertTrue(v >= 0 && v < 3);
        }
    }

    @Test
    void randomFromOfARandomReturnsTheSameObject() {
        Random random = new Random(1);
        assertSame(random, Random.from(random));
    }

    @Test
    void wrappedGeneratorCannotBeReseeded() {
        Random wrapped = Random.from(RandomGeneratorFactory.of("L64X128MixRandom").create(1));
        assertThrows(UnsupportedOperationException.class, () -> wrapped.setSeed(2));
    }

    @Test
    void clientBoundToLoopbackIsSeenFromLoopback() {
        assertEquals("127.0.0.1", SmallApiAdditions.remoteAddressSeenByServer(InetAddress.getLoopbackAddress()));
    }
}
