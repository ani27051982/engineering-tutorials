package com.tutorials.springmvc7.resilience;

import com.tutorials.springmvc7.catalog.BookService;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.resilience.annotation.EnableResilientMethods;

/**
 * Switches on {@code @Retryable} and {@code @ConcurrencyLimit} processing and declares the beans
 * that use them.
 *
 * <p>{@link EnableResilientMethods} registers two bean post-processors that wrap annotated beans
 * in proxies. Without it the annotations are silently ignored, the most common mistake with
 * them (a regression test pins that they are active).
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
@EnableResilientMethods
public class ResilienceConfig {

    /**
     * @return the simulated warehouse
     */
    @Bean
    public WarehouseClient warehouseClient() {
        return new WarehouseClient();
    }

    /**
     * @param books     catalogue service
     * @param warehouse warehouse client
     * @return the stock service (proxied because of its annotations)
     */
    @Bean
    public StockService stockService(BookService books, WarehouseClient warehouse) {
        return new StockService(books, warehouse, 300);
    }
}
