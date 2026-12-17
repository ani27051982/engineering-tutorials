package com.tutorials.springmvc7.bootstrap;

import java.util.List;

import com.tutorials.springmvc7.httpservice.StatsController;
import com.tutorials.springmvc7.jackson3.CatalogJson;
import com.tutorials.springmvc7.problem.GlobalExceptionHandler;
import com.tutorials.springmvc7.problem.InstanceInterceptor;
import com.tutorials.springmvc7.query.SearchController;
import com.tutorials.springmvc7.registrar.ExportController;
import com.tutorials.springmvc7.resilience.StockController;
import com.tutorials.springmvc7.versioning.ApiVersions;
import com.tutorials.springmvc7.versioning.BookApiController;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.ErrorResponse;
import org.springframework.web.servlet.config.annotation.ApiVersionConfigurer;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.ProblemDetailsConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * DispatcherServlet context: Spring MVC infrastructure, the Spring 7 MVC options and the web
 * components.
 *
 * <p>The three {@code configure...} methods below are each new (or newly shaped) in Spring 7:
 * <ul>
 *   <li>{@link #configureApiVersioning}: how the API version is read and which versions exist.</li>
 *   <li>{@link #configureMessageConverters(HttpMessageConverters.ServerBuilder)}: the 7.0
 *       builder-based way to customise converters (the old {@code List<HttpMessageConverter>}
 *       variant still exists but is not the recommended one).</li>
 *   <li>{@link #configureProblemDetails}: 7.1, render unhandled exceptions as problem details.</li>
 * </ul>
 * The scan lists one class per feature package and excludes {@code @Configuration} classes so
 * the root context's configuration is never instantiated a second time in this child context.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
@EnableWebMvc
@ComponentScan(basePackageClasses = {
        BookApiController.class,      // versioning
        SearchController.class,       // query
        StatsController.class,        // httpservice (server side of the "ops" group)
        StockController.class,        // resilience
        ExportController.class,       // registrar
        GlobalExceptionHandler.class  // problem (+ DiagnosticsController)
}, excludeFilters = @ComponentScan.Filter(Configuration.class))
public class WebConfig implements WebMvcConfigurer {

    /**
     * API versioning: read the version from the {@code API-Version} header; requests without it
     * are version 1.0; supported versions are detected from the {@code version} attributes of the
     * mappings (1.0, 2.0); version 1.0 announces its deprecation and sunset in response headers.
     */
    @Override
    public void configureApiVersioning(ApiVersionConfigurer configurer) {
        configurer.useRequestHeader(ApiVersions.HEADER)
                .setDefaultVersion(ApiVersions.DEFAULT)
                .setDeprecationHandler(ApiVersions.deprecationHandler());
    }

    /**
     * Uses the application's Jackson 3 settings for JSON instead of the defaults (passing the
     * BUILDER, so Spring can still add its ProblemDetail mix-in, see {@code CatalogJson}). The
     * builder keeps every other default converter (String, byte[], form...).
     */
    @Override
    public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
        builder.withJsonConverter(new JacksonJsonHttpMessageConverter(CatalogJson.builder()));
    }

    /**
     * Spring 7.1: exceptions no {@code @ExceptionHandler} handles become a generic 500
     * problem+json response instead of the container's HTML error page.
     */
    @Override
    public void configureProblemDetails(ProblemDetailsConfigurer configurer) {
        configurer.renderUnhandledExceptions(true);
    }

    /**
     * Brings back the {@code instance} member that Spring 7.1 no longer fills in by itself.
     */
    @Override
    public void addErrorResponseInterceptors(List<ErrorResponse.Interceptor> interceptors) {
        interceptors.add(new InstanceInterceptor());
    }
}
