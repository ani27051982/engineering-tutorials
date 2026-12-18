// Author: Animesh Kumar Dubey
package unit;

import static com.tutorials.tickets.examples.World.SEC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.examples.World;
import com.tutorials.tickets.flash.LoadShedder;
import com.tutorials.tickets.flash.LoadShedder.Priority;
import com.tutorials.tickets.flash.RateLimiter;
import com.tutorials.tickets.flash.SeatMapCache;
import com.tutorials.tickets.flash.TokenBucket;
import com.tutorials.tickets.flash.WaitingRoom;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The flash-sale tools: token buckets, the priority load shedder, the waiting room with
 * signed admission tokens, and the seat-map cache with its change feed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FlashSaleToolsTest {

    private static final byte[] KEY = "test-key".getBytes(StandardCharsets.UTF_8);

    @Test
    void aBucketAllowsItsBurstThenItsRate() {
        TokenBucket b = new TokenBucket(3, 2, 0);
        assertTrue(b.tryTake(0));
        assertTrue(b.tryTake(0));
        assertTrue(b.tryTake(0));
        assertFalse(b.tryTake(0));
        assertTrue(b.tryTake(500_000), "one token back after half a second at 2/s");
        assertFalse(b.tryTake(500_000));
        RateLimiter r = new RateLimiter(1, 1);
        assertTrue(r.allow("ip-1", 0));
        assertFalse(r.allow("ip-1", 0));
        assertTrue(r.allow("ip-2", 0), "keys have their own buckets");
        assertEquals(2, r.allowed());
        assertEquals(1, r.limited());
        assertEquals(2, r.evictIdle(10 * SEC));
    }

    @Test
    void priorityShedsBrowsingFirstAndCheckoutLast() {
        LoadShedder p = new LoadShedder(LoadShedder.Policy.PRIORITY, 100);
        assertFalse(p.admit(Priority.BROWSE, 50));
        assertTrue(p.admit(Priority.QUEUE, 50));
        assertFalse(p.admit(Priority.QUEUE, 80));
        assertTrue(p.admit(Priority.CHECKOUT, 99));
        assertFalse(p.admit(Priority.CHECKOUT, 100));
        LoadShedder f = new LoadShedder(LoadShedder.Policy.FIFO, 100);
        assertTrue(f.admit(Priority.BROWSE, 99), "FIFO treats every request alike");
        assertEquals(1, p.shed(Priority.BROWSE));
        assertEquals(1, p.admitted(Priority.CHECKOUT));
    }

    private static WaitingRoom room(double perSec, int maxActive) {
        WaitingRoom.Config c = new WaitingRoom.Config();
        c.admitPerSec = perSec;
        c.maxActive = maxActive;
        c.admissionTtlMicros = 60 * SEC;
        c.seatsPerShopper = 0;
        return new WaitingRoom("show", c, KEY, 0);
    }

    @Test
    void theRoomAdmitsInArrivalOrderAtItsPace() {
        WaitingRoom r = room(2, 100);
        for (int i = 0; i < 5; i++) {
            r.join("u" + i, 0);
        }
        assertEquals(1, r.join("u0", 0), "joining again keeps the place");
        assertEquals(2, r.tick(SEC, 1_000, 0));
        assertEquals(WaitingRoom.State.ADMITTED, r.status("u1", SEC).state());
        WaitingRoom.Status waiting = r.status("u4", SEC);
        assertEquals(WaitingRoom.State.WAITING, waiting.state());
        assertEquals(2, waiting.ahead());
        assertEquals(2, r.tick(2 * SEC, 1_000, 0));
        assertEquals(WaitingRoom.State.ADMITTED, r.status("u3", 2 * SEC).state());
    }

    @Test
    void theRoomCapsShoppersAndFreesASlotWhenOneFinishes() {
        WaitingRoom r = room(100, 2);
        for (int i = 0; i < 4; i++) {
            r.join("u" + i, 0);
        }
        assertEquals(2, r.tick(SEC, 1_000, 0));
        assertEquals(0, r.tick(2 * SEC, 1_000, 0));
        r.finish("u0");
        assertEquals(1, r.tick(3 * SEC, 1_000, 0));
    }

    @Test
    void theRoomLetsInOnlyAsManyAsTheSeatsCanServeAndDeclaresSoldOut() {
        WaitingRoom.Config c = new WaitingRoom.Config();
        c.admitPerSec = 1_000;
        c.maxActive = 1_000;
        c.seatsPerShopper = 2.5;
        WaitingRoom r = new WaitingRoom("show", c, KEY, 0);
        for (int i = 0; i < 10; i++) {
            r.join("u" + i, 0);
        }
        assertEquals(4, r.tick(SEC, 10, 0), "10 free seats serve 4 shoppers at 2.5 each");
        r.tick(2 * SEC, 0, 0);
        assertTrue(r.soldOut());
        assertEquals(WaitingRoom.State.SOLD_OUT, r.status("u9", 2 * SEC).state());
    }

    @Test
    void anAdmissionTokenIsForOneUserAndExpires() {
        WaitingRoom r = room(10, 10);
        r.join("ana", 0);
        r.tick(SEC, 1_000, 0);
        String token = r.status("ana", SEC).token();
        assertNotNull(token);
        assertTrue(r.verify(token, "ana", 2 * SEC));
        assertFalse(r.verify(token, "ben", 2 * SEC));
        assertFalse(r.verify(token, "ana", 62 * SEC));
        assertFalse(r.verify(token.substring(0, token.length() - 2) + "xx", "ana", 2 * SEC));
        assertFalse(r.verify(null, "ana", 2 * SEC));
        WaitingRoom other = new WaitingRoom("other", new WaitingRoom.Config(), KEY, 0);
        assertFalse(other.verify(token, "ana", 2 * SEC), "a token is for one show");
    }

    @Test
    void theSeatMapCacheServesSnapshotsForItsTtlAndKeepsAChangeFeed() {
        World w = new World();
        SeatMapCache c = new SeatMapCache(w.holds, SEC, 3);
        SeatMapCache.Snapshot s0 = c.snapshot("shw-mum-1", 0);
        w.holds.hold("shw-mum-1", List.of("E7", "E8"), "a", 100_000);
        assertSame(s0, c.snapshot("shw-mum-1", 900_000));
        assertEquals(2, c.deltasSince("shw-mum-1", s0.version()).size());
        SeatMapCache.Snapshot s1 = c.snapshot("shw-mum-1", SEC);
        assertEquals(2, SeatMapCache.counts(s1).get(com.tutorials.tickets.inventory.SeatStatus.HELD));
        w.holds.hold("shw-mum-1", List.of("C7", "C8"), "b", 2 * SEC);
        assertNull(c.deltasSince("shw-mum-1", s0.version()), "only 3 changes kept: too far behind");
        assertEquals(2, c.deltasSince("shw-mum-1", s1.version()).size());
        assertEquals(2, c.rebuilds());
        assertEquals(1, c.hits());
    }

    private static void assertSame(Object a, Object b) {
        org.junit.jupiter.api.Assertions.assertSame(a, b);
    }
}
