package microservices.apicomposition;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The result of {@link ApiComposer#compose()}: values by part name (a failed optional part is
 * absent) and the optional parts that failed, in part order.
 *
 * @author Animesh Kumar Dubey
 */
public final class Composition {

    private final Map<String, Object> values;
    private final List<PartFailure> errors;

    /**
     * Creates a result.
     *
     * @param values values by part name, in part order
     * @param errors failed optional parts
     */
    public Composition(Map<String, Object> values, List<PartFailure> errors) {
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        this.errors = List.copyOf(errors);
    }

    /**
     * Whether a part produced a value.
     *
     * @param part part name
     * @return false for a failed optional part or an unknown name
     */
    public boolean has(String part) {
        return values.containsKey(part);
    }

    /**
     * The value of a part, cast to the type the caller registered it with.
     *
     * @param part part name
     * @param type expected type
     * @param <T> value type
     * @return the value, or null for a failed optional part
     */
    public <T> T value(String part, Class<T> type) {
        return type.cast(values.get(part));
    }

    /**
     * All values by part name, in part order.
     *
     * @return unmodifiable map
     */
    public Map<String, Object> values() {
        return values;
    }

    /**
     * Failed optional parts, in part order.
     *
     * @return unmodifiable list
     */
    public List<PartFailure> errors() {
        return errors;
    }
}
