package creational.builder;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * An immutable description of an HTTP request, built step by step: the Builder pattern.
 *
 * <p>A request has six optional-ish parts. A constructor taking all six would be unreadable
 * ({@code new HttpRequest("POST", url, null, null, body, null)}), and setters would let callers
 * see a half-configured, possibly invalid object. The builder collects the parts, then
 * {@link Builder#build()} checks the whole combination once and hands out an immutable object.
 *
 * <p>Usage:
 * <pre>{@code
 * HttpRequest req = HttpRequest.builder()
 *         .method("POST")
 *         .url("https://api.example.com/orders")
 *         .header("Content-Type", "application/json")
 *         .queryParam("dryRun", "true")
 *         .body("{\"sku\":\"A1\"}")
 *         .timeout(Duration.ofSeconds(5))
 *         .build();
 * }</pre>
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpRequest {

    /** Default timeout when the caller does not set one. */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    /** Methods the builder accepts. */
    public static final Set<String> METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE");

    /** Methods that must not carry a body (their semantics ignore it, and many servers reject it). */
    private static final Set<String> NO_BODY_METHODS = Set.of("GET", "HEAD");

    private final String method;
    private final String url;
    private final Map<String, String> headers;
    private final Map<String, String> queryParams;
    private final String body;
    private final Duration timeout;

    private HttpRequest(Builder b) {
        this.method = b.method;
        this.url = b.url;
        // Defensive copies: later builder calls must not change an already built request.
        this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(b.headers));
        this.queryParams = Collections.unmodifiableMap(new LinkedHashMap<>(b.queryParams));
        this.body = b.body;
        this.timeout = b.timeout;
    }

    /**
     * Starts a new builder with method {@code GET} and the default timeout.
     *
     * @return a fresh builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * The HTTP method.
     *
     * @return upper-case method name, {@code GET} by default
     */
    public String method() {
        return method;
    }

    /**
     * The URL without the query string.
     *
     * @return the base URL
     */
    public String url() {
        return url;
    }

    /**
     * The request headers in insertion order.
     *
     * @return an unmodifiable view of the headers
     */
    public Map<String, String> headers() {
        return headers;
    }

    /**
     * The query parameters in insertion order (not yet URL-encoded).
     *
     * @return an unmodifiable view of the query parameters
     */
    public Map<String, String> queryParams() {
        return queryParams;
    }

    /**
     * The request body, if any.
     *
     * @return the body, or empty when there is none
     */
    public Optional<String> body() {
        return Optional.ofNullable(body);
    }

    /**
     * How long the client should wait for a response.
     *
     * @return a positive duration
     */
    public Duration timeout() {
        return timeout;
    }

    /**
     * The URL with the URL-encoded query string appended, before a {@code #fragment} if there is one.
     *
     * @return for example {@code https://x.test/search?q=a+b&page=2}
     */
    public String fullUrl() {
        if (queryParams.isEmpty()) {
            return url;
        }
        String query = queryParams.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
        // A client never sends what follows '#', so the query has to go in front of it.
        int hash = url.indexOf('#');
        String base = hash < 0 ? url : url.substring(0, hash);
        String fragment = hash < 0 ? "" : url.substring(hash);
        return base + (base.contains("?") ? "&" : "?") + query + fragment;
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return method + " " + fullUrl() + " headers=" + headers + " timeout=" + timeout.toMillis() + "ms"
                + (body == null ? "" : " body=" + body.length() + " chars");
    }

    /**
     * Collects the parts of an {@link HttpRequest}. Each setter validates its own argument and
     * returns {@code this} so calls can be chained; {@link #build()} validates the combination.
     */
    public static final class Builder {
        private String method = "GET";
        private String url;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private final Map<String, String> queryParams = new LinkedHashMap<>();
        private String body;
        private Duration timeout = DEFAULT_TIMEOUT;

        private Builder() {
        }

        /**
         * Sets the HTTP method.
         *
         * @param method one of {@link HttpRequest#METHODS}, any case
         * @return this builder
         * @throws IllegalArgumentException for an unsupported method
         */
        public Builder method(String method) {
            String upper = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
            if (!METHODS.contains(upper)) {
                throw new IllegalArgumentException("unsupported method: " + method);
            }
            this.method = upper;
            return this;
        }

        /**
         * Sets the URL (required).
         *
         * @param url absolute http or https URL
         * @return this builder
         */
        public Builder url(String url) {
            this.url = url;
            return this;
        }

        /**
         * Adds or replaces a header. HTTP header names ignore case, so {@code Accept} replaces
         * {@code accept}; the name is kept as written last.
         *
         * @param name header name, not blank
         * @param value header value, not null
         * @return this builder
         * @throws IllegalArgumentException if the name is blank or the value is null
         */
        public Builder header(String name, String value) {
            if (name == null || name.isBlank() || value == null) {
                throw new IllegalArgumentException("header needs a name and a value");
            }
            headers.keySet().removeIf(name::equalsIgnoreCase);
            headers.put(name, value);
            return this;
        }

        /**
         * Adds or replaces a query parameter.
         *
         * @param name parameter name, not blank
         * @param value parameter value, not null
         * @return this builder
         * @throws IllegalArgumentException if the name is blank or the value is null
         */
        public Builder queryParam(String name, String value) {
            if (name == null || name.isBlank() || value == null) {
                throw new IllegalArgumentException("query parameter needs a name and a value");
            }
            queryParams.put(name, value);
            return this;
        }

        /**
         * Sets the body. Only valid for methods other than GET and HEAD (checked in {@link #build()},
         * because the method may be set after the body).
         *
         * @param body request body, or null for none
         * @return this builder
         */
        public Builder body(String body) {
            this.body = body;
            return this;
        }

        /**
         * Sets the timeout.
         *
         * @param timeout positive duration
         * @return this builder
         * @throws IllegalArgumentException if the timeout is null, zero or negative
         */
        public Builder timeout(Duration timeout) {
            if (timeout == null || timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("timeout must be positive");
            }
            this.timeout = timeout;
            return this;
        }

        /**
         * Validates the collected parts and creates the immutable request.
         *
         * @return the built request
         * @throws IllegalStateException if the URL is missing or not http(s), or a GET/HEAD has a body
         */
        public HttpRequest build() {
            if (url == null || url.isBlank()) {
                throw new IllegalStateException("url is required");
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                throw new IllegalStateException("url must start with http:// or https://: " + url);
            }
            if (body != null && NO_BODY_METHODS.contains(method)) {
                throw new IllegalStateException(method + " request must not have a body");
            }
            return new HttpRequest(this);
        }
    }

    /**
     * Runnable demo of the Builder lesson: a full POST request built step by step, the defaults
     * of a minimal GET, a builder reused after {@code build()} without changing the first request,
     * and the validation that {@code build()} runs once over the whole combination.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=creational.builder.HttpRequest}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Builder: HttpRequest ==");
        Builder builder = builder()
                .method("post")
                .url("https://api.example.com/orders")
                .header("Content-Type", "application/json")
                .queryParam("dryRun", "true")
                .queryParam("note", "a b&c")
                .body("{\"sku\":\"A1\"}")
                .timeout(Duration.ofSeconds(5));
        HttpRequest post = builder.build();
        System.out.println("POST request -> method=" + post.method() + ", headers=" + post.headers()
                + ", body=" + post.body().orElse("") + ", timeout=" + post.timeout());
        // fullUrl() URL-encodes each query value, so "a b&c" cannot break the query string.
        System.out.println("fullUrl() -> " + post.fullUrl());
        HttpRequest get = builder().url("https://example.com/health").build();
        System.out.println("minimal GET -> method=" + get.method() + ", body present=" + get.body().isPresent()
                + ", timeout=" + get.timeout() + " (DEFAULT_TIMEOUT)");
        // The built request copied the builder's maps, so later builder calls cannot reach it.
        builder.header("X-Late", "1");
        System.out.println("builder.header(X-Late) after build -> first request headers still " + post.headers());
        try {
            builder().url("https://example.com").body("oops").build();
        } catch (IllegalStateException e) {
            System.out.println("GET with a body -> error: " + e.getMessage());
        }
        try {
            builder().method("POST").build();
        } catch (IllegalStateException e) {
            System.out.println("POST without url -> error: " + e.getMessage());
        }
    }
}
