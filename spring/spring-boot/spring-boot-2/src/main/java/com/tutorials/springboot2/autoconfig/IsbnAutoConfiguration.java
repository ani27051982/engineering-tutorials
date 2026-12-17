package com.tutorials.springboot2.autoconfig;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * A home-made auto-configuration, written the way Boot's own ones are.
 *
 * <p>Spring Boot 2.7 introduced two things shown here:
 * <ul>
 *   <li>the {@code @AutoConfiguration} annotation (a {@code @Configuration(proxyBeanMethods = false)}
 *       that also supports {@code before}/{@code after} ordering);</li>
 *   <li>registration in {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}
 *       (one class name per line) instead of the {@code EnableAutoConfiguration} key of
 *       {@code META-INF/spring.factories}. Boot 3 removed the spring.factories route entirely.</li>
 * </ul>
 *
 * <p>The conditions make the configuration polite:
 * <ul>
 *   <li>{@code @ConditionalOnProperty}: users can switch it off with {@code tutorial.isbn.enabled=false};</li>
 *   <li>{@code @ConditionalOnMissingBean}: if the application defines its own {@link IsbnValidator},
 *       ours backs off. "User configuration wins" is the core rule of auto-configuration.</li>
 * </ul>
 * Auto-configurations are processed <em>after</em> the application's own beans, which is why
 * {@code @ConditionalOnMissingBean} can see them.
 *
 * @author Animesh Kumar Dubey
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "tutorial.isbn", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(IsbnProperties.class)
public class IsbnAutoConfiguration {

    /**
     * The default validator, configured from {@code tutorial.isbn.verify-checksum}.
     *
     * @param properties bound {@code tutorial.isbn.*} settings
     * @return a validator, unless the application already declared one
     */
    @Bean
    @ConditionalOnMissingBean
    public IsbnValidator isbnValidator(IsbnProperties properties) {
        return new IsbnValidator(properties.isVerifyChecksum());
    }
}
