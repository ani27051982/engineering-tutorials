package integration.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.java18.preview.patternswitch.PatternSwitch;
import com.tutorials.java18.preview.patternswitch.PatternSwitch.Circle;
import com.tutorials.java18.preview.patternswitch.PatternSwitch.Rectangle;
import com.tutorials.java18.preview.patternswitch.PatternSwitch.Shape;
import com.tutorials.java18.preview.patternswitch.PatternSwitch.Square;
import com.tutorials.java18.simplewebserver.SimpleWebServerExample;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration (PREVIEW, JEP 420): a small HTTP API whose handler turns the request path into a
 * sealed {@link Shape} and answers with its area computed by an exhaustive pattern switch;
 * unknown input is classified by the guarded-pattern {@code describe} switch.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ShapeApiIntegrationTest {

    private HttpServer server;
    private URI base;
    private final HttpClient client = HttpClient.newHttpClient();

    /** Parses "/area/circle/2" into a shape; anything else becomes the raw string. */
    private static Object parse(String path) {
        String[] parts = path.split("/");
        if (parts.length < 4 || !parts[1].equals("area")) {
            return path;
        }
        try {
            double a = Double.parseDouble(parts[3]);
            return switch (parts[2]) {
                case "circle" -> new Circle(a);
                case "square" -> new Square(a);
                case "rectangle" -> new Rectangle(a, Double.parseDouble(parts[4]));
                default -> path;
            };
        } catch (RuntimeException e) {
            return path;
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        Object parsed = parse(exchange.getRequestURI().getPath());
        // Pattern matching on the parsed value decides status and body.
        String body;
        int status;
        if (parsed instanceof Shape shape) {
            status = 200;
            body = String.format(Locale.ROOT, "%.2f", PatternSwitch.area(shape));
        } else {
            status = 400;
            body = PatternSwitch.describe(parsed);
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ShapeApiIntegrationTest::handle);
        server.start();
        base = SimpleWebServerExample.baseUri(server);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void computesAreasForEveryShape() {
        assertEquals("12.57", SimpleWebServerExample.get(client, base, "/area/circle/2").body());
        assertEquals("9.00", SimpleWebServerExample.get(client, base, "/area/square/3").body());
        assertEquals("8.00", SimpleWebServerExample.get(client, base, "/area/rectangle/2/4").body());
    }

    @Test
    void badInputIsDescribedByThePatternSwitch() {
        var response = SimpleWebServerExample.get(client, base, "/area/hexagon/2");
        assertEquals(400, response.statusCode());
        assertEquals("a string of length 15", response.body());
    }
}
