package com.tutorials.springboot4.config;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.SpringBootVersion;
import org.springframework.core.SpringVersion;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/about}: the bound configuration plus the framework versions in use.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class AboutController {

    private final CatalogProperties properties;

    /**
     * @param properties the bound {@code catalog.*} settings
     */
    public AboutController(CatalogProperties properties) {
        this.properties = properties;
    }

    /**
     * @return name, motto (or "none"), featured authors, cache TTL and versions
     */
    @GetMapping("/api/about")
    public Map<String, Object> about() {
        // LinkedHashMap: keys come out in insertion order (a plain Map.of has no order).
        Map<String, Object> about = new LinkedHashMap<>();
        about.put("name", properties.name());
        about.put("motto", properties.motto().orElse("none"));
        about.put("featuredAuthors", properties.featuredAuthors());
        about.put("priceCacheTtl", properties.priceCacheTtl().toString());
        about.put("springBoot", SpringBootVersion.getVersion());
        about.put("springFramework", SpringVersion.getVersion());
        return about;
    }
}
