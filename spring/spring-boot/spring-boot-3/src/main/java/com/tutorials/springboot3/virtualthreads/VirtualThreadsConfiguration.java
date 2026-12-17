package com.tutorials.springboot3.virtualthreads;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * Enables {@code @Async}. The executor itself (platform or virtual threads) is chosen by Boot from
 * {@code spring.threads.virtual.enabled} (Boot 3.2+, Java 21+), see application.yml.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
@EnableAsync
public class VirtualThreadsConfiguration {
}
