package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.stream.Gatherers;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration test of the Java 22 previews together: a {@link ScopedValue} carries the tenant,
 * a {@link StructuredTaskScope} loads two data sets in parallel (subtasks inherit the tenant),
 * a stream gatherer batches the result, and a string template formats it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class RequestFanOutPreviewIntegrationTest {

    static final ScopedValue<String> TENANT = ScopedValue.newInstance();

    /** Loads item ids for the current tenant. */
    static List<Integer> loadItems() {
        return switch (TENANT.get()) {
            case "small" -> List.of(1, 2, 3);
            case "large" -> List.of(1, 2, 3, 4, 5, 6, 7);
            default -> throw new IllegalArgumentException("unknown tenant " + TENANT.get());
        };
    }

    /** Loads the page size configured for the tenant. */
    static int pageSize() {
        return TENANT.get().equals("large") ? 3 : 2;
    }

    /** Handles one request. */
    static String handle(String tenant) throws Exception {
        return ScopedValue.where(TENANT, tenant).call(() -> {
            try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                var items = scope.fork(RequestFanOutPreviewIntegrationTest::loadItems);
                var size = scope.fork(RequestFanOutPreviewIntegrationTest::pageSize);
                scope.join().throwIfFailed();
                List<List<Integer>> pages = items.get().stream().gather(Gatherers.windowFixed(size.get())).toList();
                return STR."\{TENANT.get()}: \{pages.size()} pages \{pages}";
            }
        });
    }

    /** Scoped value (tenant) + structured subtasks + gatherer windows produce the pages of each tenant. */
    @Test
    void pagesComputedWithTenantContext() throws Exception {
        assertEquals("small: 2 pages [[1, 2], [3]]", handle("small"));
        assertEquals("large: 3 pages [[1, 2, 3], [4, 5, 6], [7]]", handle("large"));
    }

    /** One failing subtask fails the request; its exception is the cause. */
    @Test
    void unknownTenantFailsWholeRequest() {
        ExecutionException e = assertThrows(ExecutionException.class, () -> handle("other"));
        assertInstanceOf(IllegalArgumentException.class, e.getCause());
    }
}
