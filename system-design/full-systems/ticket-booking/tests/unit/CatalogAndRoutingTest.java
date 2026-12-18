// Author: Animesh Kumar Dubey
package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.catalog.Catalog;
import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.core.Hashing;
import com.tutorials.tickets.routing.ShowRouter;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The catalogue (cities, venues, screens with seat maps, shows) and the router that places
 * shows on hold nodes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CatalogAndRoutingTest {

    @Test
    void theDemoCatalogueHasFourCitiesAndAHotConcert() {
        Catalog c = Catalog.demo();
        assertEquals(4, c.cities().size());
        assertEquals(49, c.shows().size());
        assertEquals(13, c.showsInCity("MUM").size());
        assertTrue(c.show("shw-concert").hot());
        assertEquals(50_000, c.screenOf("shw-concert").capacity());
        List<Long> starts = c.showsInCity("DEL").stream().map(s -> s.startsAtEpochS()).toList();
        assertEquals(starts.stream().sorted().toList(), starts, "shows in a city come in start order");
    }

    @Test
    void aCinemaScreenNumbersSeatsAcrossItsAislesAndPricesRowsByCategory() {
        Screen s = Catalog.cinemaScreen("x", "v", "Audi 1");
        assertEquals(168, s.capacity());
        assertEquals("E5", s.seats().get(s.blockStart(4, 1)).id());
        assertEquals(1, s.seat("E5").block());
        assertEquals(25_000, s.seat("E5").priceMinor());
        assertEquals(45_000, s.seat("K12").priceMinor());
        assertEquals(3, s.blocks(0));
        assertNull(s.seat("Z1"));
    }

    @Test
    void arenaSeatIdsUseADashAfterARowLabelEndingInADigit() {
        Screen a = Catalog.arena("a", "v", 2, 2, 3);
        assertEquals(12, a.capacity());
        assertEquals("S001-R01-1", a.seats().get(0).id());
        assertEquals("S002-R02-3", a.seats().get(11).id());
    }

    @Test
    void partitionsAreSpreadEvenlyAndAJoiningNodeTakesAFairShare() {
        ShowRouter r = new ShowRouter(64, List.of("n1", "n2", "n3", "n4"));
        assertEquals(Map.of("n1", 16, "n2", 16, "n3", 16, "n4", 16), r.partitionsPerNode());
        String before = r.nodeFor("shw-mum-1");
        int moved = r.addNode("n5");
        assertTrue(moved >= 10 && moved <= 16, "moved " + moved);
        for (int n : r.partitionsPerNode().values()) {
            assertTrue(n >= 12 && n <= 13, r.partitionsPerNode().toString());
        }
        String after = r.nodeFor("shw-mum-1");
        assertTrue(after.equals(before) || after.equals("n5"), "a partition only moves to the new node");
        assertEquals(r.partition("shw-mum-1"), Hashing.partition("shw-mum-1", 64));
    }

    @Test
    void aPinnedHotShowLeavesThePoolAndSplitsByRows() {
        ShowRouter r = new ShowRouter(64, List.of("n1", "n2", "hot-1", "hot-2"));
        r.pin("big", 2, List.of("hot-1", "hot-2"));
        assertEquals(List.of("n1", "n2"), r.pool());
        assertEquals("big#0", r.unitKey("big", 0, 100));
        assertEquals("big#1", r.unitKey("big", 99, 100));
        assertEquals("hot-1", r.nodeFor("big#0"));
        assertEquals("hot-2", r.nodeFor("big#1"));
        assertEquals("small", r.unitKey("small", 50, 100));
        assertTrue(List.of("n1", "n2").contains(r.nodeFor("small")));
        assertThrows(IllegalArgumentException.class, () -> r.pin("x", 0, List.of("n1")));
    }

    @Test
    void bookingsAreShardedByRegion() {
        assertEquals("bookings-west", ShowRouter.bookingShard("west"));
        assertEquals("bookings-south", ShowRouter.bookingShard("south"));
    }
}
