package integration;

import com.tutorials.springmvc6.bootstrap.BookCatalogInitializer;
import com.tutorials.springmvc6.observability.RecentRequests;
import com.tutorials.springmvc6.observability.RequestRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import support.EmbeddedTomcat;
import support.Http;
import support.Waits;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration tests for features that need the real servlet stack: container multipart parsing,
 * the observation filter, the 6.2 trailing-slash filter and HTML fragments, all over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ServletStackIntegrationTest {

    private static EmbeddedTomcat server;
    private static Http http;

    @BeforeAll
    static void start() {
        server = EmbeddedTomcat.start(BookCatalogInitializer.class);
        http = new Http(server.url(""));
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    /** Headers with just a content type, for one multipart part. */
    private static HttpHeaders headers(MediaType type) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(type);
        return headers;
    }

    @Test
    void multipartUploadIsParsedByTheContainer() {
        // Each part is an HttpEntity so it can carry its own Content-Type header; the form
        // converter writes the map as multipart/form-data.
        MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
        parts.add("metadata", new HttpEntity<>("{\"altText\":\"Green cover\"}", headers(MediaType.APPLICATION_JSON)));
        // A resource with a filename makes this part a file upload.
        parts.add("image", new HttpEntity<>(new ByteArrayResource(new byte[] {1, 2, 3}) {
            @Override
            public String getFilename() {
                return "cover.jpg";
            }
        }, headers(MediaType.IMAGE_JPEG)));

        RestClient rest = RestClient.create(server.url(""));
        ResponseEntity<String> upload = rest.post().uri("/api/books/2/cover")
                .contentType(MediaType.MULTIPART_FORM_DATA).body(parts)
                .retrieve().toEntity(String.class);
        assertThat(upload.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(upload.getBody()).contains("\"size\":3", "\"contentType\":\"image/jpeg\"");

        byte[] image = rest.get().uri("/api/books/2/cover").retrieve().body(byte[].class);
        assertThat(image).containsExactly(1, 2, 3);
    }

    @Test
    void observationFilterRecordsTheMatchedUriPattern() {
        RecentRequests recent = server.rootContext().getBean(RecentRequests.class);
        recent.clear();
        http.get("/api/books/3");
        http.get("/api/books/999");
        // The observation stops when the filter returns, which can be just after the client
        // already has the response: wait briefly instead of asserting a race.
        Waits.until(() -> recent.snapshot().size() == 2);
        assertThat(recent.snapshot()).containsExactly(
                new RequestRecord("GET", "/api/books/{id}", "200", "SUCCESS"),
                new RequestRecord("GET", "/api/books/{id}", "404", "CLIENT_ERROR"));
    }

    @Test
    void trailingSlashIsRedirectedWith308() {
        ResponseEntity<String> response = http.get("/api/books/");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PERMANENT_REDIRECT);
        assertThat(response.getHeaders().getLocation()).hasToString("/api/books");
    }

    @Test
    void htmxFragmentsAreServedAsHtml() {
        RestClient rest = RestClient.create(server.url(""));
        ResponseEntity<String> response = rest.get().uri("/ui/books?author=bloch").header("HX-Request", "true")
                .retrieve().toEntity(String.class);
        assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.TEXT_HTML)).isTrue();
        assertThat(response.getBody()).contains("Effective Java (2018)", "1 books");
    }

    @Test
    void problemDetailsUseTheirOwnMediaType() {
        ResponseEntity<String> response = http.get("/api/books/0");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        // CharacterEncodingFilter(force=true) appends ";charset=UTF-8", hence "compatible with".
        assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
    }
}
