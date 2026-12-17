package com.tutorials.springboot3;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Entry point of the Spring Boot 3.5 book-catalogue tutorial.
 *
 * <p>The class looks exactly like a Boot 2 application. What changed underneath: Java 17+ (21 here),
 * Spring Framework 6, the {@code jakarta.*} namespace, and an AOT engine that can pre-compute this
 * context at build time ({@code mvn -Pnative native:compile} turns the app into a GraalVM native image).
 *
 * @author Animesh Kumar Dubey
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SpringBoot3TutorialApplication {

    /**
     * Starts the application (embedded Tomcat 10.1 on {@code server.port}).
     *
     * @param args command-line arguments, e.g. {@code --spring.profiles.active=demo}
     */
    public static void main(String[] args) {
        SpringApplication.run(SpringBoot3TutorialApplication.class, args);
    }
}
