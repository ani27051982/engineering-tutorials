package com.tutorials.springmvc6.bootstrap;

import com.tutorials.springmvc6.binding.SearchController;
import com.tutorials.springmvc6.fragments.BookViewResolver;
import com.tutorials.springmvc6.httpinterface.CatalogApiController;
import com.tutorials.springmvc6.multipart.CoverController;
import com.tutorials.springmvc6.observability.OpsController;
import com.tutorials.springmvc6.problem.GlobalExceptionHandler;
import com.tutorials.springmvc6.rest.BookController;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.multipart.support.StandardServletMultipartResolver;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.ViewResolverRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * DispatcherServlet context: Spring MVC infrastructure plus the web components.
 *
 * <p>Notice what is <em>not</em> here compared with spring-mvc-5: no
 * {@code configurePathMatch} (PathPatternParser is the default since 6.0) and no hand-written
 * error format (ProblemDetail is built in). The scan uses class references so each feature
 * package is listed explicitly.
 *
 * <p>Pitfall avoided by the exclude filter: the {@code observability} package holds both a web
 * component ({@code OpsController}) and a root-context {@code @Configuration}
 * ({@code ObservabilityConfig}). Scanning that package from the web context would create a
 * <em>second</em> registry and handler in the child context, and the controller would read the
 * wrong (empty) one. Configuration classes are therefore never picked up by this scan; each
 * context lists its own explicitly (see {@code BookCatalogInitializer}).
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
@EnableWebMvc
@ComponentScan(basePackageClasses = {
        BookController.class,          // rest
        GlobalExceptionHandler.class,  // problem
        SearchController.class,        // binding
        CatalogApiController.class,    // httpinterface (server side)
        OpsController.class,           // observability
        CoverController.class,         // multipart (+ CoverStore)
        BookViewResolver.class         // fragments (BookUiController)
}, excludeFilters = @ComponentScan.Filter(Configuration.class))
public class WebConfig implements WebMvcConfigurer {

    /**
     * Multipart support through the Servlet container's own parser. The DispatcherServlet looks
     * the resolver up by this exact bean name.
     *
     * @return the resolver
     */
    @Bean(name = DispatcherServlet.MULTIPART_RESOLVER_BEAN_NAME)
    public StandardServletMultipartResolver multipartResolver() {
        return new StandardServletMultipartResolver();
    }

    /** Registers the hand-written HTML views of the fragments example. */
    @Override
    public void configureViewResolvers(ViewResolverRegistry registry) {
        registry.viewResolver(new BookViewResolver());
    }
}
