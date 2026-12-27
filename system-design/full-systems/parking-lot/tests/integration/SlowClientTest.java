package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.parking.ParkingApplication;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Clients that open a request and never finish it. The test takes as long as the server gives
 * a request to arrive (10 s); it waits for the answer, not for a fixed time.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SlowClientTest {

    @Test
    void clientsThatNeverFinishTheirBodyDoNotHoldEveryThreadForEver() throws Exception {
        ParkingApplication.Running app = ParkingApplication.start(0, ParkingApplication.demoConfig(), line -> { });
        List<Socket> slow = new ArrayList<>();
        try (HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            int port = app.server().port();
            for (int i = 0; i < 32; i++) { // as many as the server has threads
                Socket s = new Socket(InetAddress.getLoopbackAddress(), port);
                slow.add(s);
                s.getOutputStream().write(("POST /sites/s1/entries HTTP/1.1\r\nHost: x\r\nContent-Length: 50\r\n\r\n{")
                        .getBytes(StandardCharsets.US_ASCII));
            }
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
                    .timeout(Duration.ofSeconds(60)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode(), "the limit cut the unfinished requests off");
        } finally {
            for (Socket s : slow) {
                s.close();
            }
            app.stop();
        }
    }
}
