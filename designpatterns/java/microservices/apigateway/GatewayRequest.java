package microservices.apigateway;

import java.util.HashMap;
import java.util.Map;

/**
 * A request as seen by the gateway and by backend handlers.
 *
 * @param method HTTP method
 * @param path path without query string
 * @param headers request headers (copied, unmodifiable)
 * @param body request body, empty string for none
 *
 * @author Animesh Kumar Dubey
 */
public record GatewayRequest(String method, String path, Map<String, String> headers, String body) {

    /**
     * Normalises and copies the fields.
     *
     * @param method HTTP method
     * @param path path without query string
     * @param headers request headers
     * @param body request body, null treated as empty
     */
    public GatewayRequest {
        headers = Map.copyOf(headers);
        body = body == null ? "" : body;
    }

    /**
     * Convenience for a GET without headers.
     *
     * @param path request path
     * @return the request
     */
    public static GatewayRequest get(String path) {
        return new GatewayRequest("GET", path, Map.of(), "");
    }

    /**
     * Returns a copy with one more header.
     *
     * @param name header name
     * @param value header value
     * @return the new request
     */
    public GatewayRequest withHeader(String name, String value) {
        Map<String, String> copy = new HashMap<>(headers);
        copy.put(name, value);
        return new GatewayRequest(method, path, copy, body);
    }
}
