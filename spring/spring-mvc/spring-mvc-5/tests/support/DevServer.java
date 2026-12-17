package support;

import com.tutorials.springmvc5.bootstrap.BookCatalogInitializer;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.springframework.web.SpringServletContainerInitializer;

import java.io.File;
import java.nio.file.Files;
import java.util.Collections;

/**
 * {@code make run}: serves the catalogue on http://localhost:8080 until Ctrl+C.
 *
 * <p>Lives in the test sources because Tomcat is a test-scoped dependency: in production the WAR
 * is deployed to a container, which provides the server.
 *
 * @author Animesh Kumar Dubey
 */
public final class DevServer {

    private DevServer() {
    }

    /**
     * @param args optional port number (default 8080)
     * @throws Exception if Tomcat cannot start
     */
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        File baseDir = Files.createTempDirectory("tomcat-dev-").toFile();
        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(baseDir.getAbsolutePath());
        tomcat.setPort(port);
        tomcat.getConnector();
        Context context = tomcat.addContext("", baseDir.getAbsolutePath());
        context.addServletContainerInitializer(new SpringServletContainerInitializer(),
                Collections.<Class<?>>singleton(BookCatalogInitializer.class));
        tomcat.start();
        System.out.println("Catalogue running: try http://localhost:" + port + "/api/books");
        tomcat.getServer().await(); // block until the JVM is stopped
    }
}
