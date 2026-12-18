// Author: Animesh Kumar Dubey
package com.tutorials.tickets.inventory;

import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.catalog.SeatDef;
import java.util.HashSet;
import java.util.Set;
import java.util.function.IntPredicate;

/**
 * The single-seat rule many cinemas apply: a selection may not leave one empty seat
 * stranded between taken seats (or between a taken seat and an aisle or the wall),
 * because such a seat rarely sells; groups do not split around it and solo buyers are
 * few.
 *
 * <p>Only orphans the selection itself creates count: a seat that was already stranded
 * before does not block anyone, and a block of one seat is never an orphan.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrphanRule {

    private OrphanRule() {
    }

    /**
     * @param screen    the seat map
     * @param taken     true for a seat that is sold or held right now
     * @param selection seat indexes the buyer wants
     * @return the index of a seat the selection would strand, or -1 if it strands none
     */
    public static int check(Screen screen, IntPredicate taken, int[] selection) {
        Set<Integer> chosen = new HashSet<>();
        for (int s : selection) {
            chosen.add(s);
        }
        for (int s : selection) {
            SeatDef seat = screen.seats().get(s);
            int start = s - seat.posInBlock();
            for (int d : new int[] {-1, 1}) {
                int n = s + d;
                if (n < start || n >= start + seat.blockSize() || chosen.contains(n) || taken.test(n)) {
                    continue;
                }
                IntPredicate before = taken;
                IntPredicate after = i -> taken.test(i) || chosen.contains(i);
                if (stranded(n, start, seat.blockSize(), after) && !stranded(n, start, seat.blockSize(), before)) {
                    return n;
                }
            }
        }
        return -1;
    }

    /** A free seat is stranded when both its neighbours in the block are taken or are the block's ends. */
    private static boolean stranded(int i, int start, int size, IntPredicate taken) {
        if (size == 1) {
            return false;
        }
        boolean left = i == start || taken.test(i - 1);
        boolean right = i == start + size - 1 || taken.test(i + 1);
        return left && right;
    }

    /**
     * Counts the free seats that are stranded right now.
     *
     * @param screen the seat map
     * @param taken  true for a seat that is sold or held
     * @return the number of stranded single seats
     */
    public static int strandedSeats(Screen screen, IntPredicate taken) {
        int n = 0;
        for (SeatDef s : screen.seats()) {
            int start = s.index() - s.posInBlock();
            if (!taken.test(s.index()) && stranded(s.index(), start, s.blockSize(), taken)) {
                n++;
            }
        }
        return n;
    }
}
