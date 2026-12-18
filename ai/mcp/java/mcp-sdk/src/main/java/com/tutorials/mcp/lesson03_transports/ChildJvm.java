package com.tutorials.mcp.lesson03_transports;

import java.nio.file.Path;

import io.modelcontextprotocol.client.transport.ServerParameters;

/**
 * Builds the command that starts a {@code main} class of this module in a <b>new JVM</b>, the way a
 * host launches a stdio server: {@code java -cp <this class path> <main class>}.
 *
 * @author Animesh Kumar Dubey
 */
public final class ChildJvm {

    private ChildJvm() {
    }

    /**
     * Server parameters for {@code StdioClientTransport}.
     *
     * @param mainClass the class whose {@code main} serves MCP on stdio
     * @return command, arguments and environment for the child process
     */
    public static ServerParameters forMainClass(Class<?> mainClass) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        return ServerParameters.builder(java)
                .args("-cp", System.getProperty("java.class.path"),
                        // Start fast: a stdio server is started per host session, often per window.
                        "-XX:TieredStopAtLevel=1",
                        "-Dslf4j.provider=org.slf4j.helpers.NOP_FallbackServiceProvider",
                        "-Dslf4j.internal.verbosity=WARN",
                        mainClass.getName())
                .build();
    }
}
