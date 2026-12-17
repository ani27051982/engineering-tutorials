package microservices.correlationid;

import java.util.HashMap;
import java.util.Map;

/**
 * Case-insensitive header helpers shared by {@link Request} and {@link
 * Response}.
 *
 * @author Animesh Kumar Dubey
 */
final class Headers {

    private Headers() {
    }

    static String find(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    /** Sets {@code name}, dropping differently-cased copies so the receiver sees exactly one value. */
    static Map<String, String> with(Map<String, String> headers, String name, String value) {
        Map<String, String> copy = new HashMap<>();
        headers.forEach((k, v) -> {
            if (!k.equalsIgnoreCase(name)) {
                copy.put(k, v);
            }
        });
        copy.put(name, value);
        return copy;
    }
}
