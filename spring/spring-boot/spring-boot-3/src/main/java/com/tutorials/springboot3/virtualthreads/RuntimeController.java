package com.tutorials.springboot3.virtualthreads;

import java.util.concurrent.CompletableFuture;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/runtime/threads}: shows that both the request and the {@code @Async} task ran on
 * virtual threads.
 *
 * <p>Virtual threads (Java 21) are cheap, JVM-managed threads: blocking I/O parks them instead of
 * holding an OS thread, so a thread-per-request server scales to many concurrent blocking calls
 * without reactive code. One property switches Tomcat, {@code @Async}, scheduling and more over.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class RuntimeController {

    private final AsyncWorker worker;

    /**
     * @param worker the async service
     */
    public RuntimeController(AsyncWorker worker) {
        this.worker = worker;
    }

    /**
     * @return the request thread and the async thread, as {@code {"request":{...},"async":{...}}}
     */
    @GetMapping("/api/runtime/threads")
    public Threads threads() {
        ThreadReport request = ThreadReport.current();
        CompletableFuture<ThreadReport> async = worker.whereAmI();
        // join() blocks this (virtual) thread cheaply until the async task is done.
        return new Threads(request, async.join());
    }

    /**
     * Response body.
     *
     * @param request thread that served the HTTP request
     * @param async   thread that ran the {@code @Async} method
     */
    public record Threads(ThreadReport request, ThreadReport async) {
    }
}
