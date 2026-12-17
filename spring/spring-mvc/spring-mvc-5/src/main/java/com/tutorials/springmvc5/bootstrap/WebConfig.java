package com.tutorials.springmvc5.bootstrap;

import com.tutorials.springmvc5.cors.CorsPolicy;
import com.tutorials.springmvc5.errors.GlobalExceptionHandler;
import com.tutorials.springmvc5.functional.BookRouterConfig;
import com.tutorials.springmvc5.negotiation.BookCsvHttpMessageConverter;
import com.tutorials.springmvc5.negotiation.ContentNegotiationSettings;
import com.tutorials.springmvc5.pathpattern.PathMatchingSettings;
import com.tutorials.springmvc5.rest.BookController;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.ContentNegotiationConfigurer;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Web context of the DispatcherServlet: turns on Spring MVC and customises it in Java.
 *
 * <p>{@code @EnableWebMvc} registers the MVC infrastructure (handler mappings for annotated
 * controllers and router functions, message converters, validation, ...). Implementing
 * {@link WebMvcConfigurer} lets us adjust it. Since Spring 5.0 the interface has Java 8
 * <em>default methods</em>, so we override only what we need; the old
 * {@code WebMvcConfigurerAdapter} base class became unnecessary and is deprecated.
 *
 * <p>Component scanning is limited to the web packages, by class reference (type-safe, survives
 * renames). The repository and service come from the parent (root) context
 * ({@code catalog.CatalogConfig}).
 *
 * @author Animesh Kumar Dubey
 */
@Configuration
@EnableWebMvc
@ComponentScan(basePackageClasses = {
        BookController.class,          // rest
        GlobalExceptionHandler.class,  // errors
        BookRouterConfig.class,        // functional
        CorsPolicy.class,              // cors (StatsController)
        PathMatchingSettings.class     // pathpattern (ShelfController)
})
public class WebConfig implements WebMvcConfigurer {

    /** Adds CSV next to the default converters (JSON, String, ...), not instead of them. */
    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        // Appended last: for "Accept: */*" JSON (earlier in the list, and the default type) wins.
        converters.add(new BookCsvHttpMessageConverter());
    }

    /** ?format= parameter and Accept header; JSON by default. */
    @Override
    public void configureContentNegotiation(ContentNegotiationConfigurer configurer) {
        ContentNegotiationSettings.apply(configurer);
    }

    /** Global CORS rules for /api/**. */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        CorsPolicy.apply(registry);
    }

    /** Opt in to PathPatternParser (the default only from Spring 6). */
    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        PathMatchingSettings.apply(configurer);
    }
}
