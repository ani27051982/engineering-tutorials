package com.tutorials.springmvc5.bootstrap;

import com.tutorials.springmvc5.catalog.CatalogConfig;
import org.springframework.web.filter.CharacterEncodingFilter;
import org.springframework.web.servlet.support.AbstractAnnotationConfigDispatcherServletInitializer;

import javax.servlet.Filter;

/**
 * Boots the application in a servlet container, replacing {@code web.xml}.
 *
 * <p>How it is found: Spring's {@code SpringServletContainerInitializer} is registered with the
 * container through {@code META-INF/services/javax.servlet.ServletContainerInitializer} (Servlet
 * 3.0 feature). The container hands it every {@code WebApplicationInitializer} on the classpath,
 * and this base class then creates:
 * <ol>
 *   <li>a root {@code AnnotationConfigWebApplicationContext} from {@link #getRootConfigClasses()},
 *       registered through a {@code ContextLoaderListener};</li>
 *   <li>a {@code DispatcherServlet} with its own child context from
 *       {@link #getServletConfigClasses()}, mapped to {@link #getServletMappings()}.</li>
 * </ol>
 * The integration tests start an embedded Tomcat with exactly this class, so they exercise the
 * same startup path as a WAR deployed to a real Tomcat.
 *
 * @author Animesh Kumar Dubey
 */
public class BookCatalogInitializer extends AbstractAnnotationConfigDispatcherServletInitializer {

    /** @return configuration for the shared root context (service + repository) */
    @Override
    protected Class<?>[] getRootConfigClasses() {
        return new Class<?>[] {CatalogConfig.class};
    }

    /** @return configuration for the DispatcherServlet's web context */
    @Override
    protected Class<?>[] getServletConfigClasses() {
        return new Class<?>[] {WebConfig.class};
    }

    /** @return "/" makes the DispatcherServlet the default servlet: it receives every request */
    @Override
    protected String[] getServletMappings() {
        return new String[] {"/"};
    }

    /**
     * Servlet filters mapped in front of the DispatcherServlet.
     *
     * @return a filter forcing UTF-8 for request and response bodies
     */
    @Override
    protected Filter[] getServletFilters() {
        // Without this, form/text bodies default to ISO-8859-1 in many containers.
        return new Filter[] {new CharacterEncodingFilter("UTF-8", true)};
    }
}
