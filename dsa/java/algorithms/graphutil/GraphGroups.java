package algorithms.graphutil;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Puts vertex groups (connected components, strongly connected components) into the one
 * canonical form every language in this repo uses, so results can be compared exactly.
 * Support code, not a lesson.
 *
 * <p>Canonical form: each group sorted ascending, then the groups sorted by their first (=
 * smallest) element. Groups are disjoint, so their smallest elements are distinct and this order
 * is total. The algorithms' internal DFS orders differ; after normalising they do not matter.
 *
 * @author Animesh Kumar Dubey
 */
public final class GraphGroups {

    private GraphGroups() {
        // static helpers only
    }

    /**
     * Returns the canonical form of disjoint, non-empty vertex groups. O(V log V).
     *
     * @param groups disjoint non-empty groups in any order (not modified)
     * @return new lists: every group ascending, groups ordered by their smallest vertex
     */
    public static List<List<Integer>> normalise(List<List<Integer>> groups) {
        List<List<Integer>> out = new ArrayList<>(groups.size());
        for (List<Integer> group : groups) {
            List<Integer> sorted = new ArrayList<>(group);
            sorted.sort(null); // natural order
            out.add(sorted);
        }
        out.sort(Comparator.comparing((List<Integer> group) -> group.get(0)));
        return out;
    }
}
