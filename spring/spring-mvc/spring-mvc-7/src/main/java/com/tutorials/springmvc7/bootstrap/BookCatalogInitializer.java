package com.tutorials.springmvc7.bootstrap;

import com.tutorials.springmvc7.catalog.CatalogConfig;

import org.springframework.web.servlet.support.AbstractAnnotationConfigDispatcherServletInitializer;

/**
 * Replaces web.xml: the Servlet container finds this class through Spring's
 * {@code SpringServletContainerInitializer} and calls it at startup.
 *
 * <p>It creates two contexts: the root context from {@link CatalogConfig} (services, shared by
 * every servlet) and the DispatcherServlet's own context from {@link WebConfig} (controllers and
 * MVC infrastructure). Nothing here changed in Spring 7, apart from the Servlet 6.1 baseline
 * (Tomcat 11, Jetty 12.1; Undertow is no longer supported).
 *
 * @author Animesh Kumar Dubey
 */
public class BookCatalogInitializer extends AbstractAnnotationConfigDispatcherServletInitializer {

    @Override
    protected Class<?>[] getRootConfigClasses() {
        return new Class<?>[] {CatalogConfig.class};
    }

    @Override
    protected Class<?>[] getServletConfigClasses() {
        return new Class<?>[] {WebConfig.class};
    }

    /** The DispatcherServlet handles every path of the application. */
    @Override
    protected String[] getServletMappings() {
        return new String[] {"/"};
    }
}
