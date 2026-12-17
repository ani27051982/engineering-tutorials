package com.tutorials.springboot3.virtualthreads;

import java.util.concurrent.CompletableFuture;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * An {@code @Async} method. With {@code spring.threads.virtual.enabled=true} Boot backs the
 * {@code applicationTaskExecutor} with a {@code SimpleAsyncTaskExecutor} that starts one virtual
 * thread per task, so this method runs on a virtual thread too.
 *
 * @author Animesh Kumar Dubey
 */
@Service
public class AsyncWorker {

    /**
     * Runs on the task executor, not on the caller's thread.
     *
     * @return where it ran
     */
    @Async
    public CompletableFuture<ThreadReport> whereAmI() {
        return CompletableFuture.completedFuture(ThreadReport.current());
    }
}
