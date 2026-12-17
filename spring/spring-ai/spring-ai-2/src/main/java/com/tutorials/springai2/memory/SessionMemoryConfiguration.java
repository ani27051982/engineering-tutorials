package com.tutorials.springai2.memory;

import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Storage for session memory (Spring AI 2.1).
 *
 * <p>The session auto-configuration builds a {@code SessionService} only when exactly one
 * {@link SessionRepository} bean exists. In production you would add
 * {@code spring-ai-starter-model-session-jdbc}, which contributes a {@code JdbcSessionRepository} on
 * the application's {@code DataSource} (PostgreSQL, MySQL, MariaDB, SQL Server, H2). The tutorial keeps
 * everything in memory, so it declares the in-memory repository itself: fast, deterministic, and
 * lost on restart (fine for demos and tests).
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
public class SessionMemoryConfiguration {

    /**
     * In-memory event store for sessions.
     *
     * @return a fresh, empty repository
     */
    @Bean
    public SessionRepository sessionRepository() {
        return InMemorySessionRepository.builder().build();
    }
}
