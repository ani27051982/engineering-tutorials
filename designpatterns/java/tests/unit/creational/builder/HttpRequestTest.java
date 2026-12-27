package unit.creational.builder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import creational.builder.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for HttpRequest.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HttpRequestTest {

    @Test
    void defaultsAreGetAndThirtySeconds() {
        HttpRequest req = HttpRequest.builder().url("https://example.com").build();
        assertEquals("GET", req.method());
        assertEquals(HttpRequest.DEFAULT_TIMEOUT, req.timeout());
        assertTrue(req.body().isEmpty());
        assertTrue(req.headers().isEmpty());
    }

    @Test
    void buildsAFullRequest() {
        HttpRequest req = HttpRequest.builder()
                .method("post")
                .url("https://api.example.com/orders")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .queryParam("dryRun", "true")
                .queryParam("q", "a b&c")
                .body("{}")
                .timeout(Duration.ofSeconds(5))
                .build();
        assertEquals("POST", req.method());
        assertEquals(List.of("Content-Type", "Accept"), List.copyOf(req.headers().keySet()));
        assertEquals("https://api.example.com/orders?dryRun=true&q=a+b%26c", req.fullUrl());
        assertEquals("{}", req.body().orElseThrow());
        assertEquals(Duration.ofSeconds(5), req.timeout());
    }

    @Test
    void queryGoesAfterAnExistingQueryAndBeforeTheFragment() {
        HttpRequest.Builder b = HttpRequest.builder().queryParam("page", "2");
        assertEquals("https://x.test/?a=1&page=2", b.url("https://x.test/?a=1").build().fullUrl());
        assertEquals("https://x.test/doc?page=2#top", b.url("https://x.test/doc#top").build().fullUrl());
        assertEquals("https://x.test/doc?page=2#a?b", b.url("https://x.test/doc#a?b").build().fullUrl());
    }

    @Test
    void missingUrlFailsOnBuild() {
        assertThrows(IllegalStateException.class, () -> HttpRequest.builder().build());
        assertThrows(IllegalStateException.class, () -> HttpRequest.builder().url(" ").build());
        assertThrows(IllegalStateException.class, () -> HttpRequest.builder().url("ftp://x").build());
    }

    @Test
    void bodyOnGetFailsOnBuildEvenIfSetBeforeTheMethod() {
        HttpRequest.Builder b = HttpRequest.builder().url("https://x.test").body("data");
        assertThrows(IllegalStateException.class, b::build);
        assertEquals("data", b.method("PUT").build().body().orElseThrow());
    }

    @Test
    void settersValidateTheirArgument() {
        HttpRequest.Builder b = HttpRequest.builder();
        assertThrows(IllegalArgumentException.class, () -> b.method("TELEPORT"));
        assertThrows(IllegalArgumentException.class, () -> b.timeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> b.header("", "v"));
        assertThrows(IllegalArgumentException.class, () -> b.queryParam("k", null));
    }

    @Test
    void builtRequestIsImmutableAndIndependentOfTheBuilder() {
        HttpRequest.Builder b = HttpRequest.builder().url("https://x.test").header("A", "1");
        HttpRequest first = b.build();
        b.header("B", "2");
        assertEquals(Map.of("A", "1"), first.headers());
        assertThrows(UnsupportedOperationException.class, () -> first.headers().put("C", "3"));
    }

    @Test
    void headerNamesIgnoreCaseSoTheLastValueWins() {
        HttpRequest req = HttpRequest.builder().url("https://x.test")
                .header("accept", "text/html").header("X-Id", "1").header("Accept", "application/json").build();
        assertEquals(Map.of("Accept", "application/json", "X-Id", "1"), req.headers());
    }
}
