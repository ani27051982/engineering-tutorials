package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration test of three Java 21 previews together: a {@link ScopedValue} carries the request
 * context, a {@link StructuredTaskScope} fans the request out to two services in parallel (the
 * forked subtasks inherit the scoped value), and a string template formats the reply.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ScopedStructuredIntegrationTest {

    /** Request context, bound once per request. */
    static final ScopedValue<String> TENANT = ScopedValue.newInstance();

    /** "Service" that needs the tenant but does not get it as a parameter. */
    static List<String> loadProjects() {
        return switch (TENANT.get()) {
            case "acme" -> List.of("rocket", "anvil");
            case "globex" -> List.of("dome");
            default -> throw new IllegalStateException("unknown tenant " + TENANT.get());
        };
    }

    /** Second service. */
    static int countMembers() {
        return TENANT.get().length() * 10;
    }

    /** Handles one request: bind context, fan out, combine. */
    static String handle(String tenant) throws Exception {
        return ScopedValue.where(TENANT, tenant).call(() -> {
            try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                var projects = scope.fork(ScopedStructuredIntegrationTest::loadProjects);
                var members = scope.fork(ScopedStructuredIntegrationTest::countMembers);
                scope.join().throwIfFailed();
                return STR."\{TENANT.get()}: \{projects.get().size()} projects, \{members.get()} members";
            }
        });
    }

    /** A scoped value bound for the request is visible in every subtask forked by the structured scope. */
    @Test
    void contextFlowsIntoParallelSubtasks() throws Exception {
        assertEquals("acme: 2 projects, 40 members", handle("acme"));
        assertEquals("globex: 1 projects, 60 members", handle("globex"));
    }

    /** One failing subtask cancels its sibling and the whole request fails with its exception as the cause. */
    @Test
    void failingSubtaskFailsTheRequest() {
        ExecutionException e = assertThrows(ExecutionException.class, () -> handle("initech"));
        assertInstanceOf(IllegalStateException.class, e.getCause());
    }
}
