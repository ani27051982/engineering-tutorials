package com.tutorials.springmcp.server;

import java.util.List;

import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

import com.tutorials.springmcp.catalogue.BookCatalogue;

import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;

/**
 * The MCP server application: Spring MVC plus {@code spring-ai-starter-mcp-server-webmvc}, which
 * serves Streamable HTTP at {@code /mcp} and registers the annotated {@link CatalogueMcpTools}.
 *
 * <p>{@code main} starts it on port 8080 for {@code make run}. Tests and the demo use
 * {@link #start(int)}, which also switches off the MCP <b>client</b> auto-configuration: both starters
 * share this module's classpath, so each side has to turn the other one off.
 *
 * @author Animesh Kumar Dubey
 */
@SpringBootApplication
public class CatalogueServerApplication {

    /** Name reported in {@code serverInfo}. */
    public static final String NAME = "library-catalogue";

    /**
     * The domain service, one per application context.
     *
     * @return a freshly seeded catalogue
     */
    @Bean
    BookCatalogue bookCatalogue() {
        return new BookCatalogue();
    }

    /**
     * Origin and Host checks for {@code /mcp}. The transport checks nothing by default, while the
     * specification says a server MUST validate {@code Origin}. A deployed server lists its own names here.
     *
     * @return the customizer the auto-configuration applies to its transport builder
     */
    @Bean
    McpServerCustomizer<WebMvcStreamableServerTransportProvider.Builder> originAndHostChecks() {
        return transport -> transport.securityValidator(DefaultServerTransportSecurityValidator.builder()
                .allowedOrigins(List.of("http://localhost:*", "http://127.0.0.1:*"))
                .allowedHosts(List.of("localhost:*", "127.0.0.1:*"))
                .build());
    }

    /**
     * Starts the server on a port.
     *
     * @param port the port, 0 for a free one
     * @return the running context; close it to stop the server
     */
    public static ConfigurableApplicationContext start(int port) {
        return new SpringApplicationBuilder(CatalogueServerApplication.class)
                .properties(serverProperties(port))
                .run();
    }

    /**
     * The server's configuration, in one place so tests can reuse it.
     *
     * @param port the HTTP port
     * @return property key=value pairs
     */
    public static String[] serverProperties(int port) {
        return new String[] {
            "server.port=" + port,
            "server.address=127.0.0.1",
            "spring.main.banner-mode=off",
            "logging.level.root=WARN",
            // The annotation scanner warns about every kind of handler it did not find: noise here.
            "logging.level.org.springframework.ai.mcp.annotation=ERROR",
            // Boot shuts the web server down gracefully by default and waits up to 30 s for active
            // requests. An MCP client's open GET /mcp SSE stream is such a request, so every stop
            // would take 30 s. Production servers keep "graceful" with a short timeout instead.
            "server.shutdown=immediate",
            // ...and an immediate stop ends those open SSE streams with an async timeout, logged at WARN.
            "logging.level.org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver=ERROR",
            // A session closed by the client (DELETE /mcp) while its SSE stream is being completed
            // is logged at WARN by the SDK transport ("Failed to complete SSE builder"): harmless.
            "logging.level.io.modelcontextprotocol.spec.McpTransport=ERROR",
            "spring.ai.mcp.client.enabled=false",
            "spring.ai.mcp.server.name=" + NAME,
            "spring.ai.mcp.server.version=1.0.0",
            "spring.ai.mcp.server.instructions=Search before you reserve. Book ids look like B001, members like M-1.",
            // SYNC + STREAMABLE are the defaults; spelled out so the choice is visible.
            "spring.ai.mcp.server.type=SYNC",
            "spring.ai.mcp.server.protocol=STREAMABLE",
            "spring.ai.mcp.server.streamable-http.mcp-endpoint=/mcp",
        };
    }

    /**
     * Runs the server on http://127.0.0.1:8080/mcp until stopped.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(CatalogueServerApplication.class);
        app.setDefaultProperties(java.util.Arrays.stream(serverProperties(8080))
                .map(p -> p.split("=", 2)).collect(java.util.stream.Collectors.toMap(p -> p[0], p -> (Object) p[1])));
        app.run(args);
        System.err.println("library-catalogue MCP server on http://127.0.0.1:8080/mcp (Ctrl+C to stop)");
    }
}
