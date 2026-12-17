package com.tutorials.springboot3.lifecycle;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Takes part in the application's start/stop sequence, to show how graceful shutdown works.
 *
 * <p>On shutdown Spring stops {@link SmartLifecycle} beans phase by phase, highest phase first.
 * The embedded web server's graceful-shutdown bean runs in a high phase: it stops accepting new
 * requests and waits (up to {@code spring.lifecycle.timeout-per-shutdown-phase}) for active ones to
 * finish. Our bean uses a lower phase, so it stops <em>after</em> the web server has drained, the
 * right moment to flush buffers or deregister from a service registry.
 * Graceful shutdown arrived in Boot 2.3 and became the default in 3.4 ({@code server.shutdown=graceful}).
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class ShutdownAuditor implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ShutdownAuditor.class);

    /** Below the web server's graceful-shutdown phase, so we stop after requests have drained. */
    public static final int PHASE = 0;

    private volatile boolean running;
    private final List<String> events = new CopyOnWriteArrayList<>();

    /** Called once the context is refreshed (autoStartup is true by default). */
    @Override
    public void start() {
        running = true;
        events.add("started");
    }

    /** Called during {@code context.close()} after higher phases have stopped. */
    @Override
    public void stop() {
        running = false;
        events.add("stopped");
        // Structured logging picks up key/value pairs added through the SLF4J 2 fluent API.
        log.atInfo().addKeyValue("phase", PHASE).log("Catalogue stopped cleanly");
    }

    /** @return whether {@link #start()} ran and {@link #stop()} has not */
    @Override
    public boolean isRunning() {
        return running;
    }

    /** @return the lifecycle phase */
    @Override
    public int getPhase() {
        return PHASE;
    }

    /** @return lifecycle events in order ("started", "stopped") */
    public List<String> events() {
        return List.copyOf(events);
    }
}
