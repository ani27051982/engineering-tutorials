package com.tutorials.springmvc7.problem;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * An endpoint with a deliberate bug, to show what clients see for an exception nobody handles.
 *
 * <p>With {@code configureProblemDetails(c -> c.renderUnhandledExceptions(true))} (Spring 7.1),
 * the response is a generic 500 {@code application/problem+json}. The exception's message
 * (which here contains a pretend secret) is NOT sent: only the status and a generic title. Without
 * that option the Servlet container would render its own HTML error page.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class DiagnosticsController {

    /**
     * Always fails.
     *
     * @return never returns
     */
    @GetMapping("/api/ops/boom")
    public String boom() {
        throw new IllegalStateException("connection string jdbc:secret://admin:hunter2@db leaked into a message");
    }
}
