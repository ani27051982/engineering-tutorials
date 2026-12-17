package com.tutorials.springboot4;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.resilience.annotation.EnableResilientMethods;

/**
 * Entry point of the Spring Boot 4 book catalogue.
 *
 * <p>{@code @SpringBootApplication} looks the same as in Boot 2 and 3, but what it switches on
 * comes from many small modules now: Boot 4 split the single {@code spring-boot-autoconfigure} jar
 * into one module per technology ({@code spring-boot-webmvc}, {@code spring-boot-data-jpa},
 * {@code spring-boot-jackson}, ...), each pulled in by its starter. Only the auto-configuration
 * of starters you declare is on the classpath, so less is scanned and evaluated at startup.
 *
 * <p>{@code @EnableResilientMethods} (Spring Framework 7) activates {@code @Retryable} and
 * {@code @ConcurrencyLimit}; Boot does not switch it on by itself.
 *
 * @author Animesh Kumar Dubey
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableResilientMethods
public class SpringBoot4TutorialApplication {

    /**
     * Starts the application.
     *
     * @param args command-line arguments, e.g. {@code --spring.profiles.active=demo}
     */
    public static void main(String[] args) {
        SpringApplication.run(SpringBoot4TutorialApplication.class, args);
    }
}
