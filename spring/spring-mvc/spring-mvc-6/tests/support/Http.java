package support;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/**
 * Raw HTTP helper for the integration and regression tests, built on Spring 6.1's
 * {@link RestClient}.
 *
 * <p>{@code exchange(...)} receives every response, whatever its status, so tests can assert on
 * 4xx/5xx bodies; the body is read as a String to see exactly what went over the wire. The
 * default request factory is the JDK {@code HttpClient}, which does not follow redirects: the
 * tests can see the 308 of the trailing-slash filter.
 *
 * @author Animesh Kumar Dubey
 */
public final class Http {

    private final RestClient rest;

    /**
     * @param baseUrl e.g. {@code http://localhost:54321}
     */
    public Http(String baseUrl) {
        this.rest = RestClient.builder().baseUrl(baseUrl).build();
    }

    /**
     * @param path   path and query
     * @param accept Accept header
     * @return status, headers and body
     */
    public ResponseEntity<String> get(String path, String accept) {
        return rest.get().uri(path).header("Accept", accept).exchange((req, res) ->
                ResponseEntity.status(res.getStatusCode()).headers(res.getHeaders()).body(res.bodyTo(String.class)));
    }

    /**
     * @param path path and query
     * @return GET with {@code Accept: application/json}
     */
    public ResponseEntity<String> get(String path) {
        return get(path, MediaType.APPLICATION_JSON_VALUE);
    }

    /**
     * @param method HTTP method
     * @param path   path
     * @param json   JSON request body
     * @return status, headers and body
     */
    public ResponseEntity<String> send(HttpMethod method, String path, String json) {
        return rest.method(method).uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Accept", MediaType.APPLICATION_JSON_VALUE)
                .body(json)
                .exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                        .headers(res.getHeaders()).body(res.bodyTo(String.class)));
    }
}
