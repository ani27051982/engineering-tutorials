package com.tutorials.springboot2.config;

import com.tutorials.springboot2.profiles.WelcomeMessage;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/about}: shows the bound configuration and the active profiles, so a learner can
 * see the effect of changing application.yml or starting with {@code --spring.profiles.active=demo}.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class AboutController {

    private final CatalogProperties properties;
    private final WelcomeMessage welcome;
    private final Environment environment;

    /**
     * @param properties  bound {@code catalog.*} settings (injected like any other bean)
     * @param welcome     the profile-specific welcome bean
     * @param environment Spring's view of all property sources and profiles
     */
    public AboutController(CatalogProperties properties, WelcomeMessage welcome, Environment environment) {
        this.properties = properties;
        this.welcome = welcome;
        this.environment = environment;
    }

    /**
     * Builds the about document. A {@link LinkedHashMap} keeps the keys in insertion order,
     * so the JSON is stable and readable.
     *
     * @return name, settings, welcome text and active profiles
     */
    @GetMapping("/api/about")
    public Map<String, Object> about() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", properties.getName());
        body.put("welcome", welcome.text());
        body.put("maxPageSize", properties.getMaxPageSize());
        // Duration.toString() is ISO-8601 (PT336H), which is unambiguous for clients.
        body.put("loanPeriod", properties.getLoanPeriod().toString());
        body.put("featuredAuthors", properties.getFeaturedAuthors());
        body.put("activeProfiles", environment.getActiveProfiles());
        return body;
    }
}
