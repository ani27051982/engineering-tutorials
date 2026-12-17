package com.tutorials.springmvc5.pathpattern;

import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Switches Spring MVC from {@code AntPathMatcher} to the faster {@link PathPatternParser}.
 *
 * <p>Spring 5.0 wrote {@code PathPattern} for WebFlux: patterns are parsed once into a tree and
 * matched against the already-decoded path segments, which is faster and safer than
 * {@code AntPathMatcher}'s string matching. Spring 5.3 made it available to Spring MVC as an
 * <em>opt-in</em> (this class). Spring 6.0 made it the default, and Spring 7 deprecates the old
 * matcher for request mappings.
 *
 * <p>Besides speed it adds the {@code {*name}} syntax: "capture the rest of the path", used by
 * {@link ShelfController}. {@code AntPathMatcher} has no equivalent.
 *
 * @author Animesh Kumar Dubey
 */
public final class PathMatchingSettings {

    private PathMatchingSettings() {
    }

    /**
     * Called from {@code WebConfig.configurePathMatch}.
     *
     * @param configurer Spring MVC's path matching builder
     */
    public static void apply(PathMatchConfigurer configurer) {
        // In Spring 5.3 this parser still matches an optional trailing slash ("/api/books/"),
        // like AntPathMatcher did. Spring 6 turns that off; see the regression tests.
        configurer.setPatternParser(new PathPatternParser());
    }
}
