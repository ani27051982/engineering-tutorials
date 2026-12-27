package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.support.Backoff;
import com.tutorials.outbox.support.Hashing;
import com.tutorials.outbox.support.VirtualClock;
import com.tutorials.outbox.support.Zipf;
import java.util.Random;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Back-off, hashing, the Zipf generator and the virtual clock.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SupportTest {

    @Test
    void backoffDoublesUpToTheCapAndJittersBelowTheCeiling() {
        Backoff b = new Backoff(50, 1_000);
        assertEquals(50, b.ceilingMs(1));
        assertEquals(100, b.ceilingMs(2));
        assertEquals(800, b.ceilingMs(5));
        assertEquals(1_000, b.ceilingMs(6));
        assertEquals(1_000, b.ceilingMs(60));
        Random r = new Random(1);
        for (int i = 0; i < 1_000; i++) {
            long d = b.delayMs(4, r);
            assertTrue(d >= 1 && d <= 401);
        }
        assertThrows(IllegalArgumentException.class, () -> new Backoff(10, 5));
    }

    @Test
    void hashingIsStableAndSpreadsSequentialIds() {
        assertEquals(15, Hashing.bucket("o-42", 16), "a new hash would move every order to another partition");
        int[] counts = new int[16];
        for (int i = 0; i < 16_000; i++) {
            counts[Hashing.bucket("o-" + i, 16)]++;
        }
        for (int c : counts) {
            assertTrue(c > 850 && c < 1_150, "even spread: " + c);
        }
    }

    @Test
    void zipfMakesTheFirstRanksHot() {
        Zipf z = new Zipf(1_000, 1.1, new Random(42));
        int first = 0;
        for (int i = 0; i < 10_000; i++) {
            int k = z.next();
            assertTrue(k >= 1 && k <= 1_000);
            if (k == 1) {
                first++;
            }
        }
        assertTrue(first > 1_200, "rank 1 gets about 15% of draws: " + first);
    }

    @Test
    void virtualClockOnlyMovesForward() {
        VirtualClock c = new VirtualClock(5);
        assertEquals(15, c.advance(10));
        c.set(20);
        assertThrows(IllegalArgumentException.class, () -> c.set(19));
        assertThrows(IllegalArgumentException.class, () -> c.advance(-1));
    }
}
