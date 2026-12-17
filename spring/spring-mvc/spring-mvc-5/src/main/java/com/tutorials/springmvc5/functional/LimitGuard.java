package com.tutorials.springmvc5.functional;

import com.tutorials.springmvc5.catalog.BookService;
import com.tutorials.springmvc5.errors.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.Optional;

/**
 * A {@link HandlerFilterFunction}: code that runs around handler functions, like a servlet filter
 * but scoped to chosen routes and written as plain Java.
 *
 * <p>This one validates the optional {@code limit} query parameter before the handler runs and
 * short-circuits with a 400 when it is not a number between 1 and {@link BookService#MAX_LIMIT}.
 * A filter can call {@code next.handle(request)} (go on) or return its own response (stop).
 *
 * @author Animesh Kumar Dubey
 */
public class LimitGuard implements HandlerFilterFunction<ServerResponse, ServerResponse> {

    /**
     * @param request the incoming request
     * @param next    the rest of the chain (eventually the handler function)
     * @return the handler's response, or a 400 when the limit is invalid
     * @throws Exception whatever the handler throws (handled by the route's onError)
     */
    @Override
    public ServerResponse filter(ServerRequest request, HandlerFunction<ServerResponse> next) throws Exception {
        Optional<String> limit = request.param("limit");
        if (limit.isPresent() && !isValid(limit.get())) {
            ApiError error = ApiError.of(HttpStatus.BAD_REQUEST,
                    "limit must be between 1 and " + BookService.MAX_LIMIT, request.path());
            return ServerResponse.badRequest().contentType(MediaType.APPLICATION_JSON).body(error);
        }
        return next.handle(request); // valid or absent: continue to the handler
    }

    /** @return {@code true} when {@code raw} is an integer within 1..MAX_LIMIT */
    static boolean isValid(String raw) {
        try {
            int value = Integer.parseInt(raw);
            return value >= 1 && value <= BookService.MAX_LIMIT;
        } catch (NumberFormatException notANumber) {
            return false;
        }
    }
}
