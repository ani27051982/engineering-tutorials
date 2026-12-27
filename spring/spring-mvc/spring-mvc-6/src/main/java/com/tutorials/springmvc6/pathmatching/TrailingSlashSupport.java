package com.tutorials.springmvc6.pathmatching;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.http.HttpHeaders;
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
 * <p>One gap to close by hand: in 6.2 the redirect drops the query string, so
 * {@code /api/books/?limit=1} would become {@code /api/books} and return everything. {@link #filter()}
 * puts the query back. Spring 7.1 does this itself.
 *
 * @author Animesh Kumar Dubey
 */
public final class TrailingSlashSupport {

    private TrailingSlashSupport() {
    }

    /**
     * @return the servlet filter to register in front of the DispatcherServlet
     */
    public static Filter filter() {
        UrlHandlerFilter redirect = UrlHandlerFilter
                .trailingSlashHandler("/api/**")               // which paths to fix
                .redirect(HttpStatus.PERMANENT_REDIRECT)       // or .wrapRequest() to fix silently
                .build();
        return (request, response, chain) -> {
            String query = ((HttpServletRequest) request).getQueryString();
            if (query == null) {
                redirect.doFilter(request, response, chain);
                return;
            }
            HttpServletResponse withQuery = new HttpServletResponseWrapper((HttpServletResponse) response) {
                @Override
                public void setHeader(String name, String value) {
                    super.setHeader(name, HttpHeaders.LOCATION.equals(name) ? value + "?" + query : value);
                }
            };
            // No trailing slash: the application gets the original response, not the wrapper.
            redirect.doFilter(request, withQuery, (req, res) -> chain.doFilter(req, response));
        };
    }
}
