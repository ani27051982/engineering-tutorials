package unit;

import java.time.Clock;
import java.util.List;

import com.tutorials.springmvc7.catalog.BookRepository;
import com.tutorials.springmvc7.catalog.BookService;
import com.tutorials.springmvc7.catalog.CatalogConfig;
import com.tutorials.springmvc7.versioning.ApiVersions;
import com.tutorials.springmvc7.versioning.BookApiController;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

import support.StandaloneSetup;

/**
 * Unit tests of API versioning on {@link BookApiController}, through {@code RestTestClient}
 * bound to the controller alone (MockMvc underneath, no server, no context).
 *
 * <p>{@code .apiVersion("2.0")} on a request is RestTestClient's way of setting the version;
 * where it is written (header, query, path) is decided by the client's ApiVersionInserter. Here
 * the header is set explicitly, to make the wire format visible in the test.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VersionedControllerTest {

    private RestTestClient client;

    @BeforeEach
    void setUp() {
        BookRepository repository = new BookRepository();
        CatalogConfig.seed(repository);
        client = StandaloneSetup.client(new BookApiController(new BookService(repository, Clock.systemUTC())));
    }

    /** No header: the default version 1.0 applies, so the flat 1.0 shape comes back. */
    @Test
    void missingHeaderMeansDefaultVersion1() {
        client.get().uri("/api/books/1").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.author").isEqualTo("Joshua Bloch")
                .jsonPath("$.authors").doesNotExist();
    }

    /** Version 2.0 at the same URL: authors become a list, genre appears. */
    @Test
    void version2ReturnsRicherShapeAtSameUrl() {
        client.get().uri("/api/books/3").header(ApiVersions.HEADER, "2.0").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.authors.length()").isEqualTo(4)
                .jsonPath("$.genre").isEqualTo("software")
                .jsonPath("$.author").doesNotExist();
    }

    /** The semantic parser treats "2" as "2.0". */
    @Test
    void shortVersionIsParsedSemantically() {
        client.get().uri("/api/books/1").header(ApiVersions.HEADER, "2").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.isbn").isEqualTo("9780134685991");
    }

    /** A baseline mapping ("1.0+") serves every version from 1.0 on. */
    @Test
    void baselineVersionServesLaterVersionsToo() {
        client.get().uri("/api/books/count").header(ApiVersions.HEADER, "2.0").exchange()
                .expectStatus().isOk()
                .expectBody().json("{\"count\":5}");
        client.get().uri("/api/books/count").exchange()
                .expectStatus().isOk();
    }

    /** A version no mapping declares is refused with a 400 problem before any controller runs. */
    @Test
    void unsupportedVersionIsRejectedWith400() {
        client.get().uri("/api/books/1").header(ApiVersions.HEADER, "3.0").exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail").value(detail -> org.assertj.core.api.Assertions
                        .assertThat(String.valueOf(detail)).contains("3.0"));
    }

    /**
     * Authors are stored joined with " & " and split again when read. A null, a blank or a name
     * that contains "&" would come back as other authors than the client sent, so it is refused.
     */
    @Test
    void authorsThatWouldNotReadBackUnchangedAreRejected() {
        for (String authors : List.of("[null]", "[\"\", \" \"]", "[\"Jane Austen\", \" \"]", "[\"Simon & Schuster\"]")) {
            client.post().uri("/api/books").header(ApiVersions.HEADER, "2.0")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"isbn\":\"9780000000002\",\"title\":\"T\",\"authors\":" + authors + ",\"year\":2000,\"genre\":\"fiction\"}")
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.detail").isEqualTo("every author needs a name without '&'");
        }
    }

    /** Responses for the deprecated 1.0 carry the Deprecation, Sunset and Link headers. */
    @Test
    void deprecatedVersionAnnouncesItsSunset() {
        client.get().uri("/api/books/1").header(ApiVersions.HEADER, "1.0").exchange()
                .expectStatus().isOk()
                .expectHeader().exists("Deprecation")
                .expectHeader().valueEquals("Sunset", "Wed, 30 Jun 2027 00:00:00 GMT")
                .expectHeader().valueMatches("Link", ".*migrate-to-v2.*rel=\"deprecation\".*");
    }

    /** 2.0 responses carry no deprecation headers. */
    @Test
    void currentVersionHasNoDeprecationHeaders() {
        client.get().uri("/api/books/1").header(ApiVersions.HEADER, "2.0").exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("Deprecation")
                .expectHeader().doesNotExist("Sunset");
    }
}
