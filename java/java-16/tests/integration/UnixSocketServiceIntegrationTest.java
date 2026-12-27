package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.tutorials.java16.unixsockets.UnixSocketsExample;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration scenario: a tiny line-based "command service" on a Unix-domain socket, served by a
 * background thread and called by several clients in turn, with records as the request type.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class UnixSocketServiceIntegrationTest {

    /** A command sent by a client. */
    record Command(String verb, String argument) {
        String wire() {
            return verb + " " + argument;
        }
    }

    @TempDir
    Path dir;

    static String readAll(SocketChannel channel) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(1024);
        while (channel.read(buffer) >= 0) {
            // keep reading until the peer shuts down its output
        }
        buffer.flip();
        return StandardCharsets.UTF_8.decode(buffer).toString();
    }

    @Test
    void serverAnswersSeveralClients() throws Exception {
        assumeTrue(UnixSocketsExample.supported(), "Unix-domain sockets not supported here");
        UnixDomainSocketAddress address = UnixDomainSocketAddress.of(dir.resolve("svc.sock"));
        List<Command> commands = List.of(new Command("upper", "abc"), new Command("reverse", "abc"),
                new Command("length", "hello"));
        ExecutorService serverThread = Executors.newSingleThreadExecutor();
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(address);
            Future<Integer> served = serverThread.submit(() -> {
                int count = 0;
                for (int i = 0; i < commands.size(); i++) {
                    try (SocketChannel connection = server.accept()) {
                        String[] parts = readAll(connection).split(" ", 2);
                        String answer;
                        if (parts[0].equals("upper")) {
                            answer = parts[1].toUpperCase(Locale.ROOT);
                        } else if (parts[0].equals("reverse")) {
                            answer = new StringBuilder(parts[1]).reverse().toString();
                        } else {
                            answer = String.valueOf(parts[1].length());
                        }
                        connection.write(ByteBuffer.wrap(answer.getBytes(StandardCharsets.UTF_8)));
                        count++;
                    }
                }
                return count;
            });
            List<String> answers = new ArrayList<>();
            for (Command command : commands) {
                try (SocketChannel client = SocketChannel.open(address)) {
                    client.write(ByteBuffer.wrap(command.wire().getBytes(StandardCharsets.UTF_8)));
                    client.shutdownOutput();
                    answers.add(readAll(client));
                }
            }
            assertEquals(List.of("ABC", "cba", "5"), answers);
            assertEquals(3, served.get(10, TimeUnit.SECONDS));
        } finally {
            serverThread.shutdownNow();
        }
    }
}
