package com.tutorials.springmvc6.bootstrap;

import com.tutorials.springmvc6.catalog.CatalogConfig;
import com.tutorials.springmvc6.observability.ObservabilityConfig;
import com.tutorials.springmvc6.pathmatching.TrailingSlashSupport;
import jakarta.servlet.Filter;
import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.ServletRegistration;
import org.springframework.web.filter.CharacterEncodingFilter;
import org.springframework.web.filter.DelegatingFilterProxy;
import org.springframework.web.servlet.support.AbstractAnnotationConfigDispatcherServletInitializer;

/**
 * Boots the application in a Servlet 6.0 container (replaces {@code web.xml}).
 *
 * <p>Same mechanism as spring-mvc-5, with {@code jakarta.servlet} imports: Spring 6 is built on
 * Jakarta EE 9+ (here Jakarta EE 10), so it runs on Tomcat 10.1+, Jetty 11+ or Undertow 2.3+ and
 * no longer on Tomcat 9 / {@code javax.servlet} containers.
 *
 * @author Animesh Kumar Dubey
 */
public class BookCatalogInitializer extends AbstractAnnotationConfigDispatcherServletInitializer {

    /** Upload limits: 1 MB per file, 2 MB per request. Threshold 0: every part goes to a temporary file. */
    static final long MAX_FILE = 1024 * 1024;
    static final long MAX_REQUEST = 2 * MAX_FILE;

    /** @return root context: service, repository and observability beans */
    @Override
    protected Class<?>[] getRootConfigClasses() {
        return new Class<?>[] {CatalogConfig.class, ObservabilityConfig.class};
    }

    /** @return the DispatcherServlet's web context */
    @Override
    protected Class<?>[] getServletConfigClasses() {
        return new Class<?>[] {WebConfig.class};
    }

    /** @return "/" makes the DispatcherServlet the default servlet */
    @Override
    protected String[] getServletMappings() {
        return new String[] {"/"};
    }

    /**
     * Filters in order: observation (outermost, so it times everything), UTF-8, trailing slash.
     *
     * @return the filters mapped to the DispatcherServlet
     */
    @Override
    protected Filter[] getServletFilters() {
        return new Filter[] {
                // DelegatingFilterProxy: a servlet filter that forwards to a Spring bean of this name.
                new DelegatingFilterProxy(ObservabilityConfig.FILTER_BEAN),
                new CharacterEncodingFilter("UTF-8", true),
                TrailingSlashSupport.filter()
        };
    }

    /**
     * Enables multipart parsing by the container for the DispatcherServlet (Servlet 3.0+ API).
     *
     * @param registration the DispatcherServlet registration
     */
    @Override
    protected void customizeRegistration(ServletRegistration.Dynamic registration) {
        registration.setMultipartConfig(new MultipartConfigElement(null, MAX_FILE, MAX_REQUEST, 0));
    }
}
