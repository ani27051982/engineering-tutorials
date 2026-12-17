package support;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.startup.Tomcat;
import org.springframework.web.SpringServletContainerInitializer;
import org.springframework.web.WebApplicationInitializer;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.support.WebApplicationContextUtils;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Collections;

/**
 * Starts a real embedded Tomcat 9 on a random free port, booted by a
 * {@link WebApplicationInitializer} exactly as a standalone Tomcat would boot the WAR.
 *
 * <p>Why not just MockMvc? MockMvc skips the servlet container: no real sockets, no real
 * {@code ServletContainerInitializer} discovery, no filters registered by the initializer. The
 * integration suite uses this class to test the whole stack over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
public final class EmbeddedTomcat implements AutoCloseable {

    private final Tomcat tomcat;
    private final Context context;

    private EmbeddedTomcat(Tomcat tomcat, Context context) {
        this.tomcat = tomcat;
        this.context = context;
    }

    /**
     * Starts Tomcat with the given initializer on port 0 (the OS picks a free port, so parallel
     * builds never clash).
     *
     * @param initializer the application's WebApplicationInitializer class
     * @return the running server; close it in {@code @AfterAll}
     */
    public static EmbeddedTomcat start(Class<? extends WebApplicationInitializer> initializer) {
        try {
            File baseDir = Files.createTempDirectory("tomcat-").toFile();
            Tomcat tomcat = new Tomcat();
            tomcat.setBaseDir(baseDir.getAbsolutePath());
            tomcat.setPort(0);
            tomcat.getConnector(); // creates the default HTTP connector
            // Root context path "" with an empty document base (the app serves no static files).
            Context context = tomcat.addContext("", baseDir.getAbsolutePath());
            // Exactly what the container does for a WAR: Spring's SCI receives the initializer class.
            context.addServletContainerInitializer(new SpringServletContainerInitializer(),
                    Collections.<Class<?>>singleton(initializer));
            tomcat.start();
            return new EmbeddedTomcat(tomcat, context);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (LifecycleException e) {
            throw new IllegalStateException("Tomcat did not start", e);
        }
    }

    /** @return the port the OS assigned */
    public int port() {
        return tomcat.getConnector().getLocalPort();
    }

    /**
     * @param path absolute path such as "/api/books"
     * @return full URL on this server
     */
    public String url(String path) {
        return "http://localhost:" + port() + path;
    }

    /** @return the root Spring context created by the initializer (for looking up beans) */
    public WebApplicationContext rootContext() {
        return WebApplicationContextUtils.getRequiredWebApplicationContext(context.getServletContext());
    }

    /** Stops and destroys Tomcat (and with it the Spring contexts). */
    @Override
    public void close() {
        try {
            tomcat.stop();
            tomcat.destroy();
        } catch (LifecycleException e) {
            throw new IllegalStateException(e);
        }
    }
}
