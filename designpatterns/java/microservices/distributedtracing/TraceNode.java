package microservices.distributedtracing;

import java.util.List;

/**
 * One span in a rebuilt trace.
 *
 * @param span the finished span
 * @param children child nodes ordered by start time, then span id
 *
 * @author Animesh Kumar Dubey
 */
public record TraceNode(SpanData span, List<TraceNode> children) {

    /**
     * Copies the children.
     *
     * @param span the finished span
     * @param children child nodes
     */
    public TraceNode {
        children = List.copyOf(children);
    }

    /**
     * The span's duration.
     *
     * @return milliseconds
     */
    public long durationMs() {
        return span.durationMs();
    }
}
