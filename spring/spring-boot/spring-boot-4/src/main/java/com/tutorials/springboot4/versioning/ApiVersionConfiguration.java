package com.tutorials.springboot4.versioning;

import java.net.URI;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.accept.ApiVersionDeprecationHandler;
import org.springframework.web.accept.StandardApiVersionDeprecationHandler;

/**
 * The part of API versioning that properties cannot express: deprecating version 1.0.
 *
 * <p>Boot 4 configures versioning from {@code spring.mvc.apiversion.*} (see application.yml:
 * header name, default version, supported versions). For anything richer it picks up beans of
 * type {@code ApiVersionResolver}, {@code ApiVersionParser} and {@link ApiVersionDeprecationHandler}.
 * Declaring this bean is all it takes; no {@code WebMvcConfigurer} needed.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
public class ApiVersionConfiguration {

    /** When 1.0 stops working, announced in the {@code Sunset} header. */
    public static final ZonedDateTime V1_SUNSET = ZonedDateTime.of(2027, 6, 30, 0, 0, 0, 0, ZoneOffset.UTC);

    /**
     * @return handler adding Deprecation, Sunset and Link headers to 1.0 responses
     */
    @Bean
    public ApiVersionDeprecationHandler apiVersionDeprecationHandler() {
        StandardApiVersionDeprecationHandler handler = new StandardApiVersionDeprecationHandler();
        handler.configureVersion("1.0")
                .setDeprecationDate(ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC))
                .setDeprecationLink(URI.create("https://catalog.example.com/docs/migrate-to-v2"))
                .setSunsetDate(V1_SUNSET);
        return handler;
    }
}
