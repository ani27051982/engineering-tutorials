package com.tutorials.springmvc6.pathmatching;

import org.springframework.http.HttpStatus;
import org.springframework.web.filter.UrlHandlerFilter;

/**
 * Handles URLs with a trailing slash ({@code /api/books/}) after Spring 6 stopped matching them.
 *
 * <p>Background:
 * <ul>
 *   <li>Spring 6.0 made {@code PathPatternParser} the default (opt-in in 5.3) and turned
 *       <em>off</em> trailing-slash matching: {@code @GetMapping("/api/books")} no longer answers
 *       {@code /api/books/}. Matching both was ambiguous and a source of security bugs (a rule on
 *       {@code /admin} not covering {@code /admin/}).</li>
 *   <li>Spring 6.2 added {@link UrlHandlerFilter} for applications whose clients still send the
 *       slash: it either <b>redirects</b> to the URL without the slash, or <b>wraps</b> the request
 *       so the rest of the stack sees the path without it.</li>
 * </ul>
 * This app redirects with 308 Permanent Redirect, which (unlike 301) tells clients to repeat the
 * same method and body, so a POST stays a POST.
 *
 * @author Animesh Kumar Dubey
 */
public final class TrailingSlashSupport {

    private TrailingSlashSupport() {
    }

    /**
     * @return the servlet filter to register in front of the DispatcherServlet
     */
    public static UrlHandlerFilter filter() {
        return UrlHandlerFilter
                .trailingSlashHandler("/api/**")               // which paths to fix
                .redirect(HttpStatus.PERMANENT_REDIRECT)       // or .wrapRequest() to fix silently
                .build();
    }
}
