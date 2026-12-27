package com.tutorials.springmvc5.functional;

import com.tutorials.springmvc5.catalog.BookNotFoundException;
import com.tutorials.springmvc5.errors.ApiError;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Declares the functional routes of the API as a {@link RouterFunction} bean (Spring 5.2+ for MVC).
 *
 * <p>With {@code @EnableWebMvc}, the DispatcherServlet picks up every {@code RouterFunction} bean
 * automatically (via {@code RouterFunctionMapping}) next to the annotated controllers, so both
 * programming models can live in one application. Here they share the same service, which makes
 * the difference purely about style:
 * <ul>
 *   <li>routing is visible in one place, as code, and can be composed and unit-tested;</li>
 *   <li>no reflection or annotation scanning on the request path;</li>
 *   <li>errors are handled per route with {@code onError} (controller advice does not apply).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Configuration
public class BookRouterConfig {

    /**
     * The read-only functional API under {@code /fn/books}.
     *
     * @param handler the handler functions (method references below)
     * @return the routes
     */
    @Bean
    public RouterFunction<ServerResponse> bookRoutes(BookHandler handler) {
        return RouterFunctions.route()
                // path(...) groups routes under a common prefix, like @RequestMapping on a class.
                .path("/fn/books", builder -> builder
                        .GET("/{id}", handler::get)   // GET /fn/books/{id}
                        .GET(handler::list))          // GET /fn/books (no extra pattern)
                // A filter wraps every route of this builder, wherever in the chain it is declared.
                .filter(new LimitGuard())
                // Error handling per route: the functional replacement for @ExceptionHandler.
                .onError(BookNotFoundException.class, (ex, request) -> ServerResponse
                        .status(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(ApiError.of(HttpStatus.NOT_FOUND, ex.getMessage(), request.path())))
                .onError(NumberFormatException.class, (ex, request) -> ServerResponse
                        .badRequest()
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(ApiError.of(HttpStatus.BAD_REQUEST, "id must be a number", request.path())))
                .build();
    }
}
