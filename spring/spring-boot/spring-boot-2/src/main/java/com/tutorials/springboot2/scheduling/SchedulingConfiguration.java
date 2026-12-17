package com.tutorials.springboot2.scheduling;

import com.tutorials.springboot2.catalog.BookRepository;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} processing, but only when {@code catalog.report.enabled=true}.
 *
 * <p>Putting {@code @EnableScheduling} behind a condition (instead of on the main class) keeps
 * background threads out of tests that don't need them, and lets operators switch jobs off per
 * environment. Boot auto-configures the {@code TaskScheduler} (pool size {@code spring.task.scheduling.pool.size}).
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "catalog.report", name = "enabled", havingValue = "true")
public class SchedulingConfiguration {

    /**
     * @param repository where the job counts books
     * @return the job; Spring finds its {@code @Scheduled} method because it is a bean
     */
    @Bean
    public InventoryReportJob inventoryReportJob(BookRepository repository) {
        return new InventoryReportJob(repository, Clock.systemUTC());
    }
}
