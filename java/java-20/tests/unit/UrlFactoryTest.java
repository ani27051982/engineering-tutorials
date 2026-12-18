package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java20.urlfactory.UrlFactory;
import java.net.URI;
import java.net.URL;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link UrlFactory}: building URLs from URIs (the Java 20 replacement for the
 * deprecated URL constructors), {@code URL.of}, resolution and strict parsing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class UrlFactoryTest {

    @Test
    void textIsParsedAsUriThenConverted() throws Exception {
        URL url = UrlFactory.fromText("https://example.org:8443/a/b?x=1#top");
        assertEquals("https", url.getProtocol());
        assertEquals(8443, url.getPort());
        assertEquals("/a/b", url.getPath());
        assertEquals("x=1", url.getQuery());
        assertEquals("top", url.getRef());
    }

    @Test
    void urlOfWithNullHandlerUsesTheDefaultHandler() throws Exception {
        URL url = UrlFactory.withDefaultHandler(URI.create("http://localhost:8080/health"));
        assertEquals("http://localhost:8080/health", url.toExternalForm());
    }

    @Test
    void relativeReferencesAreResolvedOnTheUri() throws Exception {
        assertEquals("https://example.org/a/d.html",
                UrlFactory.resolve("https://example.org/a/b/c.html", "../d.html").toString());
    }

    @Test
    void malformedTextIsRejectedUpFront() {
        // Error path: a space is illegal in a URI.
        assertThrows(IllegalArgumentException.class, () -> UrlFactory.fromText("http://example.org/a b"));
        assertEquals("new URL accepts it: /a b; URI.create rejects it (IllegalArgumentException)",
                UrlFactory.leniencyComparison("http://example.org/a b"));
    }

    @Test
    void relativeUriCannotBecomeAUrl() {
        assertEquals("IllegalArgumentException", UrlFactory.relativeToUrl());
    }

    @Test
    void unknownSchemeIsAMalformedUrl() {
        // The URI is fine, but no protocol handler exists for it.
        assertThrows(java.net.MalformedURLException.class, () -> UrlFactory.fromText("nosuchscheme://host/x"));
    }

    /** A well-formed URL suits both; a relative reference has no protocol for new URL, but is a valid URI. */
    @Test
    void leniencyComparisonForValidAndRelativeText() {
        assertEquals("new URL accepts it: /docs/index.html; URI accepts it",
                UrlFactory.leniencyComparison("https://example.org/docs/index.html"));
        assertEquals("new URL rejects it; URI accepts it", UrlFactory.leniencyComparison("docs/index.html"));
    }
}
