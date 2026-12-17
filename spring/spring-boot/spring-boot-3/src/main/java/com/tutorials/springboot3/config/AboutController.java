package com.tutorials.springboot3.config;

import com.tutorials.springboot3.aot.WelcomeText;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/about}: shows the bound {@link CatalogProperties} and the welcome text resource.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class AboutController {

    private final CatalogProperties properties;
    private final WelcomeText welcome;

    /**
     * @param properties bound settings
     * @param welcome    classpath text (see the aot package)
     */
    public AboutController(CatalogProperties properties, WelcomeText welcome) {
        this.properties = properties;
        this.welcome = welcome;
    }

    /**
     * @return the about document; a record keeps the JSON field order equal to the component order
     */
    @GetMapping("/api/about")
    public About about() {
        return new About(properties.name(), welcome.read(), properties.featuredAuthors(),
                properties.pricing().baseUrl().toString(), properties.pricing().timeout().toString());
    }

    /**
     * Response body.
     *
     * @param name            library name
     * @param welcome         welcome text
     * @param featuredAuthors highlighted authors
     * @param pricingBaseUrl  configured pricing service
     * @param pricingTimeout  ISO-8601 duration
     */
    public record About(String name, String welcome, List<String> featuredAuthors, String pricingBaseUrl,
                        String pricingTimeout) {
    }
}
