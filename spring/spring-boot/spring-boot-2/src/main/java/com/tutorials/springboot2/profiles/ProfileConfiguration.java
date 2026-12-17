package com.tutorials.springboot2.profiles;

import com.tutorials.springboot2.config.CatalogProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Registers exactly one {@link WelcomeMessage}, depending on the active profiles.
 *
 * <p>{@code @Profile} accepts expressions: {@code "demo"} means the demo profile is active,
 * {@code "!demo"} means it is not. Activate profiles with {@code spring.profiles.active}
 * (property, env var {@code SPRING_PROFILES_ACTIVE}, or {@code @ActiveProfiles} in tests).
 * Boot 2.4 also added profile groups ({@code spring.profiles.group.demo=...}, see application.yml).
 *
 * <p>{@code proxyBeanMethods = false} skips the CGLIB subclass Spring would otherwise generate for
 * the configuration class; it is the recommended setting when bean methods don't call each other.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
public class ProfileConfiguration {

    /**
     * Default (non-demo) message: formal, uses the configured library name.
     *
     * @param properties catalogue settings
     * @return the formal message
     */
    @Bean
    @Profile("!demo")
    public WelcomeMessage formalWelcome(CatalogProperties properties) {
        return () -> "Welcome to " + properties.getName() + ".";
    }

    /**
     * Demo message: friendly, so a demo visibly differs from a "real" run.
     *
     * @param properties catalogue settings
     * @return the friendly message
     */
    @Bean
    @Profile("demo")
    public WelcomeMessage friendlyWelcome(CatalogProperties properties) {
        return () -> "Hi! This is the " + properties.getName() + " demo - have a look around.";
    }
}
