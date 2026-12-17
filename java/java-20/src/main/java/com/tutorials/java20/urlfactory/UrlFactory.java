package com.tutorials.java20.urlfactory;

import java.io.PrintStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;

/**
 * Java 20 (Standard, API): the {@link URL} constructors are deprecated; build URLs from a
 * {@link URI} with {@link URI#toURL()} or the new {@link URL#of(URI, java.net.URLStreamHandler)}.
 *
 * <p>{@code new URL(String)} parses leniently and does no real validation: spaces, unescaped
 * characters and odd forms are accepted and only fail (or misbehave) later. {@link URI}
 * implements RFC 2396 parsing, rejects malformed input up front, and offers {@code resolve},
 * {@code normalize} and proper encoding. Java 20 deprecates all {@code URL} constructors
 * (not for removal) and points to:
 * <ul>
 *   <li>{@code URI.create(text).toURL()} or {@code new URI(...).toURL()} for normal use;</li>
 *   <li>{@code URL.of(URI uri, URLStreamHandler handler)} (new) when a custom protocol
 *       handler is needed; {@code null} handler means the default.</li>
 * </ul>
 * Remember too that {@code URL.equals}/{@code hashCode} may resolve host names over the network;
 * {@code URI.equals} never does, so URIs are the right keys for maps and sets.
 *
 * @author Animesh Kumar Dubey
 */
public final class UrlFactory {

    private UrlFactory() {
    }

    /** The recommended way since Java 20: parse as a URI (strict), then convert. */
    public static URL fromText(String text) throws MalformedURLException {
        return URI.create(text).toURL();
    }

    /** New in Java 20: URL.of(URI, handler); a null handler selects the protocol's default. */
    public static URL withDefaultHandler(URI uri) throws MalformedURLException {
        return URL.of(uri, null);
    }

    /** Resolving a relative reference is a URI job: the URL is created only at the end. */
    public static URL resolve(String base, String relative) throws MalformedURLException {
        return URI.create(base).resolve(relative).normalize().toURL();
    }

    /** The deprecated constructor accepts a space in the path; URI parsing does not. */
    @SuppressWarnings("deprecation") // the point of the example is the deprecated constructor
    public static String leniencyComparison(String text) {
        String old;
        try {
            old = "new URL accepts it: " + new URL(text).getPath();
        } catch (MalformedURLException e) {
            old = "new URL rejects it";
        }
        String strict;
        try {
            URI.create(text);
            strict = "URI accepts it";
        } catch (IllegalArgumentException e) {
            // URI.create wraps the checked URISyntaxException in an IllegalArgumentException.
            strict = "URI.create rejects it (IllegalArgumentException)";
        }
        return old + "; " + strict;
    }

    /** A relative URI cannot become a URL: toURL() throws IllegalArgumentException. */
    public static String relativeToUrl() {
        try {
            URI.create("docs/index.html").toURL();
            return "converted?!";
        } catch (IllegalArgumentException | MalformedURLException e) {
            return e.getClass().getSimpleName();
        }
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 20, API] URL constructors deprecated: URI.toURL() and URL.of(URI, handler)");
        try {
            URL url = fromText("https://openjdk.org:443/projects/jdk/20/?tab=jeps");
            out.println("protocol=" + url.getProtocol() + " host=" + url.getHost() + " port=" + url.getPort()
                    + " path=" + url.getPath() + " query=" + url.getQuery());
            out.println("URL.of(uri, null) = " + withDefaultHandler(URI.create("http://localhost:8080/health")));
            out.println("resolve(\"https://example.org/a/b/c.html\", \"../d.html\") = "
                    + resolve("https://example.org/a/b/c.html", "../d.html"));
        } catch (MalformedURLException e) {
            throw new IllegalStateException(e);
        }
        out.println("\"http://example.org/a b\": " + leniencyComparison("http://example.org/a b"));
        out.println("relative URI toURL() -> " + relativeToUrl());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
