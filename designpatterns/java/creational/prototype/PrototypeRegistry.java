package creational.prototype;

import java.util.Map;
import java.util.List;
import java.util.TreeMap;

/**
 * A catalogue of named prototype documents ("invoice", "meeting-notes", ...). Callers ask for a
 * name and get a fresh deep copy they can edit freely.
 *
 * <p>The registry stores its own copy at registration time, so a caller that keeps editing the
 * object it registered cannot change the template behind the registry's back.
 *
 * @author Animesh Kumar Dubey
 */
public final class PrototypeRegistry {

    private final Map<String, Document> prototypes = new TreeMap<>();

    /** Creates an empty registry. */
    public PrototypeRegistry() {
        // nothing registered yet
    }

    /**
     * Registers (or replaces) a template.
     *
     * @param name template name, not blank
     * @param prototype the template; a deep copy is stored
     * @throws IllegalArgumentException if the name is blank or the prototype is null
     */
    public void register(String name, Document prototype) {
        if (name == null || name.isBlank() || prototype == null) {
            throw new IllegalArgumentException("need a name and a prototype");
        }
        prototypes.put(name, prototype.deepCopy());
    }

    /**
     * Creates a new document from a template.
     *
     * @param name template name
     * @return a deep copy of the template
     * @throws IllegalArgumentException if no template has that name
     */
    public Document create(String name) {
        Document prototype = prototypes.get(name);
        if (prototype == null) {
            throw new IllegalArgumentException("unknown prototype: " + name);
        }
        return prototype.deepCopy();
    }

    /**
     * The registered names.
     *
     * @return template names in sorted order
     */
    public List<String> names() {
        return List.copyOf(prototypes.keySet());
    }
}
