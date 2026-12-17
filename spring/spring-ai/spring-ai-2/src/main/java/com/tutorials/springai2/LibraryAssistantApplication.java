package com.tutorials.springai2;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point of the Spring AI 2.x tutorial app: a "library assistant" for a small book catalogue.
 *
 * <p>Every feature package under {@code com.tutorials.springai2} shows one part of Spring AI 2.1
 * (ChatClient, prompt templates, structured output, advisors, session memory, tool calling with the
 * ToolCallingAdvisor, embeddings, ETL, RAG and evaluation) on Spring Boot 4 and Jackson 3. The code
 * mirrors the spring-ai-1 module class by class, so a diff of the two shows the upgrade. They all talk to the deterministic fake models in
 * {@code com.tutorials.springai2.fake}, so the app starts and answers without any API key.
 *
 * <p>Run it with {@code mvn spring-boot:run} and try
 * {@code curl -s localhost:8080/api/assistant/ask -H 'Content-Type: application/json' -d '{"question":"hello"}'}.
 *
 * @author Animesh Kumar Dubey
 */
@SpringBootApplication
public class LibraryAssistantApplication {

    /**
     * Starts the Spring Boot application.
     *
     * @param args command line arguments, passed on to Spring Boot (for example {@code --server.port=9090})
     */
    public static void main(String[] args) {
        // SpringApplication creates the context, runs auto-configuration (which builds the
        // ChatClient.Builder, SessionService and ToolCallingManager beans from Spring AI's
        // auto-configuration modules) and starts embedded Tomcat.
        SpringApplication.run(LibraryAssistantApplication.class, args);
    }
}
