package microservices.correlationid;

import java.util.Map;

/**
 * A minimal in-process HTTP request.
 *
 * @param method HTTP method
 * @param path request path
 * @param headers headers (copied, unmodifiable)
 * @param body body, empty for none
 *
 * @author Animesh Kumar Dubey
 */
public record Request(String method, String path, Map<String, String> headers, String body) {

    /**
     * Copies the headers.
     *
     * @param method HTTP method
     * @param path request path
     * @param headers headers
     * @param body body, null treated as empty
     */
    public Request {
        headers = Map.copyOf(headers);
        body = body == null ? "" : body;
    }

    /**
     * A request without headers or body.
     *
     * @param method HTTP method
     * @param path request path
     */
    public Request(String method, String path) {
        this(method, path, Map.of(), "");
    }

    /**
     * Case-insensitive header lookup.
     *
     * @param name header name
     * @return the value, or null
     */
    public String header(String name) {
        return Headers.find(headers, name);
    }

    /**
     * A copy with {@code name} set, replacing differently-cased copies.
     *
     * @param name header name
     * @param value header value
     * @return the new request
     */
    public Request withHeader(String name, String value) {
        return new Request(method, path, Headers.with(headers, name, value), body);
    }
}
