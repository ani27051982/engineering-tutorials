package regression.datastructures;

import datastructures.disjointset.DisjointSet;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Named regression tests for {@link DisjointSet}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DisjointSetNamedBugsTest {

    /** On equal ranks the FIRST argument's root must become the parent (the fixtures compare roots). */
    @Test
    void unionByRankTieMakesFirstRootParent() {
        DisjointSet s = new DisjointSet(4);
        s.union(3, 1);
        assertEquals(3, s.find(1));
        s.union(0, 2);
        s.union(0, 3); // tie at rank 1: 0's root wins
        assertEquals(0, s.find(1));
    }

    /**
     * Incrementing the rank on every union made ranks meaningless, so a small tree could be hung
     * above a big one: here 4 must go under 0, not 0 under 4.
     */
    @Test
    void unionByRankIncrementsRankOnlyOnTie() {
        DisjointSet s = new DisjointSet(5);
        s.union(0, 1); // rank(0) = 1
        s.union(0, 2); // lower rank joins: rank(0) stays 1
        s.union(3, 4); // rank(3) = 1
        s.union(0, 3); // tie: 0 wins, rank(0) = 2
        s.union(4, 2); // find(4) = 0 already: same set
        assertEquals(0, s.find(4));
        DisjointSet t = new DisjointSet(4);
        t.union(0, 1); // rank(0) = 1
        t.union(0, 2); // rank(0) must stay 1
        t.union(3, 0); // rank(3) = 0 < 1: 3 goes under 0
        assertEquals(0, t.find(3));
    }

    /** union() of two elements already together must return false and keep the set count. */
    @Test
    void unionSameSetReturnsFalseAndKeepsCount() {
        DisjointSet s = new DisjointSet(3);
        s.union(0, 1);
        assertFalse(s.union(1, 0));
        assertFalse(s.union(2, 2));
        assertEquals(2, s.count());
        assertEquals(List.of(List.of(0, 1), List.of(2)), s.groups());
    }
}
