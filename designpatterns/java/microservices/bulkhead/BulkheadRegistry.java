package microservices.bulkhead;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One {@link Bulkhead} per downstream dependency, so a slow one cannot starve
 * the others.
 *
 * @author Animesh Kumar Dubey
 */
public final class BulkheadRegistry {

    private final Map<String, Bulkhead> bulkheads = new TreeMap<>();

    /** Creates an empty registry. */
    public BulkheadRegistry() {
    }

    /**
     * Creates the bulkhead for a dependency.
     *
     * @param name dependency name
     * @param maxConcurrent slots, at least 1
     * @param maxQueue waiting calls, not negative
     * @return the new bulkhead
     * @throws IllegalArgumentException if the name is taken or the limits are invalid
     */
    public synchronized Bulkhead register(String name, int maxConcurrent, int maxQueue) {
        if (bulkheads.containsKey(name)) {
            throw new IllegalArgumentException("bulkhead '" + name + "' already registered");
        }
        Bulkhead bulkhead = new Bulkhead(name, maxConcurrent, maxQueue);
        bulkheads.put(name, bulkhead);
        return bulkhead;
    }

    /**
     * Looks up a bulkhead.
     *
     * @param name dependency name
     * @return its bulkhead
     * @throws IllegalArgumentException if no bulkhead has that name
     */
    public synchronized Bulkhead get(String name) {
        Bulkhead bulkhead = bulkheads.get(name);
        if (bulkhead == null) {
            throw new IllegalArgumentException("no bulkhead named '" + name + "'");
        }
        return bulkhead;
    }

    /**
     * All registered names.
     *
     * @return names in sorted order
     */
    public synchronized List<String> names() {
        return new ArrayList<>(bulkheads.keySet());
    }
}
