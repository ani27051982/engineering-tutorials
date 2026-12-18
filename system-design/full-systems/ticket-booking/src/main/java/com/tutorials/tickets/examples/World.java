// Author: Animesh Kumar Dubey
package com.tutorials.tickets.examples;

import com.tutorials.tickets.booking.BookingService;
import com.tutorials.tickets.booking.PaymentGateway;
import com.tutorials.tickets.catalog.Catalog;
import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.InventoryDb;
import com.tutorials.tickets.inventory.SeatStatus;
import com.tutorials.tickets.routing.ShowRouter;
import com.tutorials.tickets.tickets.TicketSigner;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One deterministic copy of the platform for a worked example: the demo catalogue, four
 * hold nodes (the concert pinned to its own), hold tokens h1, h2, ..., a fake payment
 * provider, a signer with a fixed key and the booking saga. Time is passed in by the
 * example, in microseconds.
 *
 * @author Animesh Kumar Dubey
 */
public final class World {

    /** One minute in microseconds. */
    public static final long MIN = 60_000_000L;
    /** One second in microseconds. */
    public static final long SEC = 1_000_000L;

    /** The catalogue. */
    public final Catalog catalog = Catalog.demo();
    /** The router. */
    public final ShowRouter router = new ShowRouter(64, List.of("hold-1", "hold-2", "hold-3", "hold-4"));
    /** The database. */
    public final InventoryDb db;
    /** The hold service. */
    public final HoldService holds;
    /** The payment fake. */
    public final PaymentGateway gateway = new PaymentGateway(18143);
    /** The signer. */
    public final TicketSigner signer = new TicketSigner("k1", 18143);
    /** The booking saga. */
    public final BookingService bookings;

    /**
     * @param hc hold settings
     * @param db the database
     * @param bc booking settings
     */
    public World(HoldService.Config hc, InventoryDb db, BookingService.Config bc) {
        this.db = db;
        router.pin("shw-concert", 1, List.of("hold-hot-1"));
        holds = HoldService.withCounterTokens(catalog, router, db, hc);
        bookings = new BookingService(catalog, holds, gateway, signer, bc);
    }

    /** A world with default settings and a synchronously replicated database. */
    public World() {
        this(new HoldService.Config(), InventoryDb.sync(), new BookingService.Config());
    }

    /**
     * @param hc hold settings
     */
    public World(HoldService.Config hc) {
        this(hc, InventoryDb.sync(), new BookingService.Config());
    }

    /**
     * The seat map as text, one string per row: F free, H held, S sold, a space at each
     * aisle.
     *
     * @param showId show
     * @param now    microseconds
     * @return rows like "A  FFFF FFFFFFFFFF FFFF"
     */
    public List<String> map(String showId, long now) {
        return render(catalog.screenOf(showId), holds.snapshot(showId, now));
    }

    /**
     * @param screen a screen
     * @param status one status per seat
     * @return rows as text
     */
    public static List<String> render(Screen screen, SeatStatus[] status) {
        List<String> out = new ArrayList<>();
        for (int r = 0; r < screen.rows().size(); r++) {
            StringBuilder b = new StringBuilder(String.format("%-2s ", screen.rows().get(r).label()));
            for (int blk = 0; blk < screen.blocks(r); blk++) {
                if (blk > 0) {
                    b.append(' ');
                }
                int start = screen.blockStart(r, blk);
                int size = screen.rows().get(r).blocks()[blk];
                for (int i = 0; i < size; i++) {
                    b.append(switch (status[start + i]) {
                        case FREE -> 'F';
                        case HELD -> 'H';
                        default -> 'S';
                    });
                }
            }
            out.add(b.toString());
        }
        return out;
    }

    /**
     * A map that keeps the order its keys were given in, so the golden files are stable.
     *
     * @param kv keys and values, alternating
     * @return the map
     */
    public static Map<String, Object> ordered(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    /**
     * @param v a number
     * @param digits decimals
     * @return rounded
     */
    public static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }
}
