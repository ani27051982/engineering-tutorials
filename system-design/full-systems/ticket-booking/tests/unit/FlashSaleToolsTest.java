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
import com.tutorials.tickets.inventory.HoldService;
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
        assertEquals(2, r.keys());
        assertEquals(2, r.evictIdle(10 * SEC));
        assertEquals(0, r.keys());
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
    void aCancelledSeatOpensASoldOutShowAgainForThoseWhoWait() {
        WaitingRoom r = new WaitingRoom("show", new WaitingRoom.Config(), KEY, 0);
        r.join("ben", 0);
        r.join("cai", 0);
        r.tick(SEC, 0, 0);
        assertEquals(WaitingRoom.State.SOLD_OUT, r.status("ben", SEC).state());
        assertEquals(1L, r.counters().get("sold_out"));
        assertEquals(0L, r.counters().get("waiting"));
        assertEquals(1, r.tick(2 * SEC, 2, 0), "a booking was cancelled: two seats are enough for one shopper");
        assertEquals(WaitingRoom.State.ADMITTED, r.status("ben", 2 * SEC).state(), "the place in line was kept");
        WaitingRoom.Status cai = r.status("cai", 2 * SEC);
        assertEquals(WaitingRoom.State.WAITING, cai.state());
        assertEquals(0, cai.ahead());
        r.finish("ben");
        assertEquals(0, r.tick(3 * SEC, 0, 2));
        assertEquals(WaitingRoom.State.WAITING, r.status("cai", 3 * SEC).state(), "held seats may come back");
        r.tick(4 * SEC, 0, 0);
        assertEquals(WaitingRoom.State.SOLD_OUT, r.status("cai", 4 * SEC).state(), "and sold out once more");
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
    void aShopperWhoseAdmissionRanOutIsToldSoAndCanJoinAgainAtTheEnd() {
        WaitingRoom r = room(1, 10);
        r.join("ana", 0);
        r.join("ben", 0);
        r.tick(SEC, 1_000, 0);
        assertEquals(1, r.join("ana", 2 * SEC), "a live admission keeps its place");
        long later = 62 * SEC; // ana was let in at 1 s for 60 s and took a phone call
        WaitingRoom.Status st = r.status("ana", later);
        assertEquals(WaitingRoom.State.EXPIRED, st.state());
        assertNull(st.token(), "a dead token helps nobody");
        assertEquals(3, r.join("ana", later), "a new place behind everyone");
        assertEquals(WaitingRoom.State.WAITING, r.status("ana", later).state());
        r.tick(later + SEC, 1_000, 0);
        r.tick(later + 2 * SEC, 1_000, 0);
        String token = r.status("ana", later + 2 * SEC).token();
        assertTrue(r.verify(token, "ana", later + 3 * SEC));
    }

    @Test
    void theLineHasAnEnd() {
        WaitingRoom.Config c = new WaitingRoom.Config();
        c.admitPerSec = 1;
        c.seatsPerShopper = 0;
        c.maxWaiting = 2;
        WaitingRoom r = new WaitingRoom("show", c, KEY, 0);
        assertEquals(1, r.join("a", 0));
        assertEquals(2, r.join("b", 0));
        assertEquals(0, r.join("c", 0), "full");
        assertEquals(WaitingRoom.State.UNKNOWN, r.status("c", 0).state());
        assertEquals(1, r.join("a", 0), "people in line keep their place");
        r.tick(SEC, 1_000, 0);
        assertEquals(3, r.join("c", SEC), "one was let in, so there is room again");
    }

    @Test
    void aSeatMapFromBeforeARestartIsTooOldWhateverItsVersion() {
        World before = new World();
        SeatMapCache c = new SeatMapCache(before.holds, SEC, 100);
        assertNull(c.deltasSince("shw-mum-1", 99_999), "a version this show has not reached");
        before.holds.hold("shw-mum-1", List.of("E7", "E8"), "a", 0);
        assertNull(c.deltasSince("shw-mum-1", 3));
        assertEquals(0, c.deltasSince("shw-mum-1", 2).size());

        // the restarted service counts on from its clock, so an old number can never be reached again
        HoldService.Config hc = new HoldService.Config();
        hc.firstVersion = 1_000;
        World after = new World(hc);
        SeatMapCache fresh = new SeatMapCache(after.holds, SEC, 100);
        assertNull(fresh.deltasSince("shw-mum-1", 2), "nothing has changed yet, but the client's map is not this one");
        assertEquals(1_000, fresh.snapshot("shw-mum-1", 0).version());
        after.holds.hold("shw-mum-1", List.of("C7", "C8"), "b", SEC);
        assertNull(fresh.deltasSince("shw-mum-1", 2));
        assertEquals(2, fresh.deltasSince("shw-mum-1", 1_000).size());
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
