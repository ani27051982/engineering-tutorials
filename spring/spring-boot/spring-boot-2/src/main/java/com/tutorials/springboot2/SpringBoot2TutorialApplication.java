package com.tutorials.springboot2;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Entry point of the Spring Boot 2.7 book-catalogue tutorial.
 *
 * <p>{@code @SpringBootApplication} is three annotations in one:
 * <ul>
 *   <li>{@code @SpringBootConfiguration}: this class is a configuration class (it can declare beans);</li>
 *   <li>{@code @EnableAutoConfiguration}: Boot looks at the classpath (Tomcat? H2? JPA?) and configures
 *       the matching infrastructure for us, unless we already defined our own beans;</li>
 *   <li>{@code @ComponentScan}: every {@code @Component}/{@code @Service}/{@code @RestController} in this
 *       package and below is registered.</li>
 * </ul>
 * {@code @ConfigurationPropertiesScan} (Boot 2.2+) finds every {@code @ConfigurationProperties} class
 * in the same packages, so we don't have to list them in {@code @EnableConfigurationProperties}.
 *
 * <p>Run it with {@code make run} (profile "demo") or {@code mvn spring-boot:run}.
 *
 * @author Animesh Kumar Dubey
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SpringBoot2TutorialApplication {

    /**
     * Starts the application: creates the ApplicationContext, starts embedded Tomcat on
     * {@code server.port} (8080 by default) and runs every {@code CommandLineRunner}.
     *
     * @param args command-line arguments, e.g. {@code --server.port=9090} (they override application.yml)
     */
    public static void main(String[] args) {
        SpringApplication.run(SpringBoot2TutorialApplication.class, args);
    }
}
