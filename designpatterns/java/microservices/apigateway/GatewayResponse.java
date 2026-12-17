package microservices.apigateway;

import java.util.HashMap;
import java.util.Map;

/**
 * A response returned by handlers and by the gateway.
 *
 * @param status HTTP status code
 * @param headers response headers (copied, unmodifiable)
 * @param body response body
 *
 * @author Animesh Kumar Dubey
 */
public record GatewayResponse(int status, Map<String, String> headers, String body) {

    /**
     * Copies the headers.
     *
     * @param status HTTP status code
     * @param headers response headers
     * @param body response body
     */
    public GatewayResponse {
        headers = Map.copyOf(headers);
    }

    /**
     * A response without headers.
     *
     * @param status HTTP status code
     * @param body response body
     * @return the response
     */
    public static GatewayResponse of(int status, String body) {
        return new GatewayResponse(status, Map.of(), body);
    }

    /**
     * Returns a copy with one more header.
     *
     * @param name header name
     * @param value header value
     * @return the new response
     */
    public GatewayResponse withHeader(String name, String value) {
        Map<String, String> copy = new HashMap<>(headers);
        copy.put(name, value);
        return new GatewayResponse(status, copy, body);
    }
}
