package com.tutorials.springai1;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point of the Spring AI 1.x tutorial app: a "library assistant" for a small book catalogue.
 *
 * <p>Every feature package under {@code com.tutorials.springai1} shows one part of Spring AI 1.1
 * (ChatClient, prompt templates, structured output, advisors, chat memory, tool calling,
 * embeddings, ETL, RAG and evaluation). They all talk to the deterministic fake models in
 * {@code com.tutorials.springai1.fake}, so the app starts and answers without any API key.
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
        // ChatClient.Builder, ChatMemory and ToolCallingManager beans from Spring AI's
        // auto-configuration modules) and starts embedded Tomcat.
        SpringApplication.run(LibraryAssistantApplication.class, args);
    }
}
