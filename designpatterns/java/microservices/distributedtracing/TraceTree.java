package microservices.distributedtracing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A trace rebuilt from its spans, with durations and the critical path.
 *
 * @author Animesh Kumar Dubey
 */
public final class TraceTree {

    // Start time first; the span id makes the order total, so every language agrees.
    private static final Comparator<SpanData> ORDER =
            Comparator.comparingLong(SpanData::startMs).thenComparing(SpanData::spanId);

    private final List<TraceNode> roots;

    private TraceTree(List<TraceNode> roots) {
        this.roots = List.copyOf(roots);
    }

    /**
     * Rebuilds the tree of one trace. A span whose parent is not among {@code spans} becomes an
     * extra root: its parent's service may simply not have reported yet.
     *
     * @param spans the finished spans of one trace, in any order
     * @return the tree
     * @throws TraceException for no spans, several traces, a duplicated span id or a cycle
     */
    public static TraceTree buildTrace(List<SpanData> spans) {
        if (spans.isEmpty()) {
            throw new TraceException("no spans");
        }
        Set<String> ids = new HashSet<>();
        Set<String> traces = new HashSet<>();
        for (SpanData s : spans) {
            traces.add(s.traceId());
            if (!ids.add(s.spanId())) {
                throw new TraceException("duplicate span id " + s.spanId());
            }
        }
        if (traces.size() != 1) {
            throw new TraceException("spans belong to more than one trace");
        }
        Map<String, List<SpanData>> children = new HashMap<>();
        List<SpanData> rootSpans = new ArrayList<>();
        for (SpanData s : spans) {
            if (s.parentId() != null && ids.contains(s.parentId())) {
                children.computeIfAbsent(s.parentId(), k -> new ArrayList<>()).add(s);
            } else {
                rootSpans.add(s);
            }
        }
        rootSpans.sort(ORDER);
        int[] reached = {0};
        List<TraceNode> roots = new ArrayList<>();
        for (SpanData root : rootSpans) {
            roots.add(node(root, children, reached));
        }
        if (reached[0] != spans.size()) {
            // Every unreached span has a parent inside the set: they point at each other in a loop.
            throw new TraceException("cycle in parent ids");
        }
        return new TraceTree(roots);
    }

    private static TraceNode node(SpanData span, Map<String, List<SpanData>> children, int[] reached) {
        reached[0]++;
        List<SpanData> kids = new ArrayList<>(children.getOrDefault(span.spanId(), List.of()));
        kids.sort(ORDER);
        List<TraceNode> nodes = new ArrayList<>();
        for (SpanData kid : kids) {
            nodes.add(node(kid, children, reached));
        }
        return new TraceNode(span, nodes);
    }

    /**
     * Top-level nodes: the real root plus any orphans, in start order.
     *
     * @return the roots
     */
    public List<TraceNode> roots() {
        return roots;
    }

    /**
     * A text waterfall: {@code service:name 12ms}, two spaces per level, {@code " ERROR"} for failed spans.
     *
     * @return one line per span, pre-order
     */
    public List<String> render() {
        List<String> lines = new ArrayList<>();
        for (TraceNode root : roots) {
            render(root, 0, lines);
        }
        return lines;
    }

    private static void render(TraceNode node, int depth, List<String> lines) {
        SpanData s = node.span();
        lines.add("  ".repeat(depth) + s.service() + ":" + s.name() + " " + node.durationMs() + "ms"
                + (s.status() == SpanStatus.ERROR ? " ERROR" : ""));
        for (TraceNode child : node.children()) {
            render(child, depth + 1, lines);
        }
    }

    /**
     * From the first root, follows the child that finished last until a leaf. Of children that ran at
     * the same time, that is the one the parent waited for. Children that ran one after another all
     * took their share, and this simple path names only the last. Ties keep the earlier child.
     *
     * @return the nodes on the critical path, root first
     */
    public List<TraceNode> criticalPath() {
        List<TraceNode> path = new ArrayList<>();
        TraceNode current = roots.get(0);
        path.add(current);
        while (!current.children().isEmpty()) {
            TraceNode best = current.children().get(0);
            for (TraceNode child : current.children()) {
                if (child.span().endMs() > best.span().endMs()) {
                    best = child;
                }
            }
            current = best;
            path.add(current);
        }
        return path;
    }
}
