package com.tutorials.springmvc5.cors;

import org.springframework.web.servlet.config.annotation.CorsRegistry;

/**
 * Global CORS (Cross-Origin Resource Sharing) rules for the {@code /api/**} endpoints.
 *
 * <p>Browsers block a page on {@code https://shop.example.org} from calling this API on another
 * origin unless the API answers with {@code Access-Control-Allow-Origin}. Spring MVC handles the
 * preflight {@code OPTIONS} request and adds the headers for us from these rules.
 *
 * <p>{@code allowedOriginPatterns} is new in Spring 5.3: unlike {@code allowedOrigins} it accepts
 * wildcards such as {@code https://*.example.org} and, unlike {@code "*"}, it can be combined
 * with {@code allowCredentials(true)} because Spring echoes back the concrete matching origin.
 *
 * @author Animesh Kumar Dubey
 */
public final class CorsPolicy {

    /** Any subdomain of example.org over HTTPS, on any port. */
    public static final String ALLOWED_ORIGIN_PATTERN = "https://*.example.org:[*]";

    private CorsPolicy() {
    }

    /**
     * Registers the rules; called from {@code WebConfig.addCorsMappings}.
     *
     * @param registry Spring MVC's CORS registry
     */
    public static void apply(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOriginPatterns(ALLOWED_ORIGIN_PATTERN)
                .allowedMethods("GET", "POST", "PUT", "DELETE")
                .allowedHeaders("Content-Type")
                .exposedHeaders("Location")   // let browser JS read the Location of new books
                .allowCredentials(true)
                .maxAge(3600);                // browsers may cache the preflight answer for an hour
    }
}
