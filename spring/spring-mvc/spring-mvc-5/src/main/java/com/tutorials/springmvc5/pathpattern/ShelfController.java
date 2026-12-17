package com.tutorials.springmvc5.pathpattern;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Browses virtual shelves such as {@code /api/shelves/fiction/classics/russian}.
 *
 * <p>{@code {*path}} is PathPattern-only syntax (enabled by {@link PathMatchingSettings}): it
 * captures zero or more remaining segments, including the leading slash, into one variable.
 * With the old AntPathMatcher you would need {@code /**} plus manual parsing of the request URI.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class ShelfController {

    /**
     * {@code GET /api/shelves/{*path}}
     *
     * @param path the captured rest of the path, e.g. "/fiction/classics" ("" for the root)
     * @return the path and its individual segments
     */
    @GetMapping("/api/shelves/{*path}")
    public Map<String, Object> shelf(@PathVariable String path) {
        // Split "/fiction/classics" into ["fiction", "classics"], dropping empty pieces.
        List<String> segments = Arrays.stream(path.split("/"))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("path", path.isEmpty() ? "/" : path);
        body.put("depth", segments.size());
        body.put("segments", segments);
        return body;
    }
}
