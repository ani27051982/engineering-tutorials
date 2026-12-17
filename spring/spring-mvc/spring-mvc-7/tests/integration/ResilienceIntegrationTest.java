package integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.tutorials.springmvc7.catalog.BookNotFoundException;
import com.tutorials.springmvc7.catalog.CatalogConfig;
import com.tutorials.springmvc7.resilience.StockService;
import com.tutorials.springmvc7.resilience.WarehouseClient;
import com.tutorials.springmvc7.resilience.WarehouseUnavailableException;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.resilience.InvocationRejectedException;

/**
 * {@code @Retryable} and {@code @ConcurrencyLimit} in a real (root) application context: the
 * annotations only work through the proxies {@code @EnableResilientMethods} creates, so they
 * cannot be unit tested with {@code new StockService(...)}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ResilienceIntegrationTest {

    private static AnnotationConfigApplicationContext context;
    private static StockService stock;
    private static WarehouseClient warehouse;

    @BeforeAll
    static void start() {
        context = new AnnotationConfigApplicationContext(CatalogConfig.class);
        stock = context.getBean(StockService.class);
        warehouse = context.getBean(WarehouseClient.class);
    }

    @AfterAll
    static void stop() {
        context.close();
    }

    @BeforeEach
    void resetWarehouse() {
        warehouse.reset();
    }

    /** The bean is a proxy: proof that @EnableResilientMethods did its job. */
    @Test
    void stockServiceIsProxied() {
        assertThat(AopUtils.isAopProxy(stock)).isTrue();
    }

    /** Two failures then success: the caller sees only the success. */
    @Test
    void retryableRecoversWithinOneCall() {
        warehouse.failNextCalls(2);
        assertThat(stock.stockFor(1).copies()).isEqualTo(7);
        assertThat(warehouse.calls()).isEqualTo(3);
    }

    /** max-retries=3 from catalog.properties: 4 attempts, then the last exception is thrown. */
    @Test
    void retryableGivesUpAfterConfiguredRetries() {
        warehouse.failNextCalls(100);
        assertThatThrownBy(() -> stock.stockFor(1)).isInstanceOf(WarehouseUnavailableException.class);
        assertThat(warehouse.calls()).isEqualTo(4);
    }

    /** Not in "includes": a missing book fails at once, the warehouse is never called. */
    @Test
    void notFoundIsNotRetried() {
        assertThatThrownBy(() -> stock.stockFor(999)).isInstanceOf(BookNotFoundException.class);
        assertThat(warehouse.calls()).isZero();
    }

    /** Limit 1 with REJECT: of several concurrent reindex calls exactly one runs, the rest fail fast. */
    @Test
    void concurrencyLimitRejectsParallelCalls() throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            List<CompletableFuture<String>> calls = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                calls.add(CompletableFuture.supplyAsync(stock::reindex, pool));
            }
            long rejected = calls.stream().filter(f -> {
                try {
                    f.join();
                    return false;
                } catch (Exception e) {
                    return e.getCause() instanceof InvocationRejectedException;
                }
            }).count();
            // One call ran (300 ms); the others arrived while it was running and were rejected.
            assertThat(rejected).isEqualTo(2);
        }
        // Once the running call finished, the next one is accepted again.
        assertThat(stock.reindex()).startsWith("reindex #");
    }
}
