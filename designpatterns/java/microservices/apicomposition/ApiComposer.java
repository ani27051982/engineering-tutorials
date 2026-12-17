package microservices.apicomposition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The API Composition pattern: answer one query by calling several services and joining the
 * results in memory.
 *
 * <p>Two rules make a composer predictable:
 * <ul>
 *   <li><b>Every part is called exactly once</b>, in registration order, whatever happened to the
 *       parts before it. In production the calls are a parallel fan-out (all in flight at once, so
 *       the latency is the slowest call, not the sum); this in-process version is sequential but
 *       keeps the same semantics: failures are judged only after every call has returned.</li>
 *   <li><b>Required vs optional.</b> A failed required part fails the request with a
 *       {@link CompositionException} naming the first failed required part. A failed optional
 *       part gives a partial result: its value is absent and it is listed in
 *       {@link Composition#errors()}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ApiComposer {

    private record Part(String name, boolean required, Supplier<?> fetch) {
    }

    private final List<Part> parts = new ArrayList<>();

    /** Creates a composer with no parts. */
    public ApiComposer() {
        // parts are added with addPart
    }

    /**
     * Adds a part.
     *
     * @param name unique part name
     * @param required whether a failure of this part fails the whole composition
     * @param fetch calls one downstream service; a thrown {@link RuntimeException} is a failure
     * @return this composer, for chaining
     * @throws IllegalArgumentException for a duplicate name
     */
    public ApiComposer addPart(String name, boolean required, Supplier<?> fetch) {
        for (Part p : parts) {
            if (p.name().equals(name)) {
                throw new IllegalArgumentException("duplicate part '" + name + "'");
            }
        }
        parts.add(new Part(name, required, fetch));
        return this;
    }

    /**
     * Calls every part once, in order, then judges the failures.
     *
     * @return the values and the failed optional parts
     * @throws CompositionException naming the first failed required part
     */
    public Composition compose() {
        Map<String, Object> values = new LinkedHashMap<>();
        List<Part> failed = new ArrayList<>();
        List<RuntimeException> causes = new ArrayList<>();
        for (Part part : parts) {
            // No early exit: a parallel fan-out has already sent every request by the time the
            // first one fails.
            try {
                values.put(part.name(), part.fetch().get());
            } catch (RuntimeException e) {
                failed.add(part);
                causes.add(e);
            }
        }
        List<PartFailure> errors = new ArrayList<>();
        for (int i = 0; i < failed.size(); i++) {
            if (failed.get(i).required()) {
                throw new CompositionException(failed.get(i).name(), causes.get(i));
            }
            errors.add(new PartFailure(failed.get(i).name(), String.valueOf(causes.get(i).getMessage())));
        }
        return new Composition(values, errors);
    }
}
