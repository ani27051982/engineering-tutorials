package support;

import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;

/**
 * Tiny HTTP client for the integration tests, built on Spring's own {@link RestTemplate}.
 *
 * <p>RestTemplate throws on 4xx/5xx by default; tests want to assert on error responses, so a
 * no-op {@link ResponseErrorHandler} makes every status a normal return value. Bodies are read
 * as raw strings so the tests see exactly what went over the wire.
 *
 * @author Animesh Kumar Dubey
 */
public final class Http {

    private final RestTemplate rest = new RestTemplate();

    /** Creates the client with error handling switched off. */
    public Http() {
        rest.setErrorHandler(new ResponseErrorHandler() {
            @Override
            public boolean hasError(ClientHttpResponse response) {
                return false; // never treat a status as an exception
            }

            @Override
            public void handleError(ClientHttpResponse response) {
                // not called because hasError is always false
            }
        });
    }

    /**
     * @param url    full URL
     * @param accept the Accept header value, e.g. "application/json"
     * @return status, headers and body
     */
    public ResponseEntity<String> get(String url, String accept) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(Collections.singletonList(MediaType.parseMediaType(accept)));
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<Void>(headers), String.class);
    }

    /**
     * @param url full URL
     * @return GET with {@code Accept: application/json}
     */
    public ResponseEntity<String> get(String url) {
        return get(url, "application/json");
    }

    /**
     * Sends a JSON body.
     *
     * @param method POST, PUT ...
     * @param url    full URL
     * @param json   request body
     * @return status, headers and body
     */
    public ResponseEntity<String> send(HttpMethod method, String url, String json) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
        return rest.exchange(url, method, new HttpEntity<>(json, headers), String.class);
    }

    /**
     * @param url full URL
     * @return DELETE response
     */
    public ResponseEntity<String> delete(String url) {
        return rest.exchange(url, HttpMethod.DELETE, HttpEntity.EMPTY, String.class);
    }
}
