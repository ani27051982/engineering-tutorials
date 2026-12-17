package microservices.correlationid;

import java.util.Map;

/**
 * A minimal in-process HTTP response.
 *
 * @param status HTTP status code
 * @param headers headers (copied, unmodifiable)
 * @param body body
 *
 * @author Animesh Kumar Dubey
 */
public record Response(int status, Map<String, String> headers, String body) {

    /**
     * Copies the headers.
     *
     * @param status HTTP status code
     * @param headers headers
     * @param body body, null treated as empty
     */
    public Response {
        headers = Map.copyOf(headers);
        body = body == null ? "" : body;
    }

    /**
     * A response without headers.
     *
     * @param status HTTP status code
     * @param body body
     * @return the response
     */
    public static Response of(int status, String body) {
        return new Response(status, Map.of(), body);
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
     * @return the new response
     */
    public Response withHeader(String name, String value) {
        return new Response(status, Headers.with(headers, name, value), body);
    }
}
