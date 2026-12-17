package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java11.httpclient.HttpClientExample;
import com.tutorials.java11.jfr.FlightRecorderExample;
import com.tutorials.java11.security.ModernCryptoExample;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import javax.crypto.KeyAgreement;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A small "secure order service" that uses several Java 11 features together:
 *
 * <ol>
 *   <li>the client and the server agree on a key with X25519 (JEP 324), exchanging only public
 *       keys (X.509-encoded, Base64 in an HTTP header);</li>
 *   <li>the client encrypts the order with ChaCha20-Poly1305 (JEP 329) and POSTs it with the
 *       standard {@code HttpClient} (JEP 321);</li>
 *   <li>the server decrypts, appends the order to a ledger file with {@code Files.writeString}
 *       and the client checks it with {@code Files.readString} + {@code String.lines()};</li>
 *   <li>each accepted order also becomes a Flight Recorder event (JEP 328).</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SecureOrderServiceIntegrationTest {

    @TempDir
    Path dir;

    private HttpServer server;
    private URI base;
    private KeyPair serverKeys;
    private Path ledger;
    private final List<String> accepted = Collections.synchronizedList(new ArrayList<>());

    /** SHA-256 of the raw X25519 secret gives a 256-bit ChaCha20 key (a minimal key derivation). */
    private static SecretKey deriveKey(PrivateKey own, PublicKey peer) throws Exception {
        KeyAgreement agreement = KeyAgreement.getInstance("X25519");
        agreement.init(own);
        agreement.doPhase(peer, true);
        byte[] hashed = MessageDigest.getInstance("SHA-256").digest(agreement.generateSecret());
        return new SecretKeySpec(hashed, "ChaCha20");
    }

    /** Decodes a Base64 X.509 public key from a header. */
    private static PublicKey decodePublicKey(String base64) throws Exception {
        return KeyFactory.getInstance("X25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
    }

    /** Starts the order server: GET /key returns its public key, POST /orders accepts sealed orders. */
    @BeforeEach
    void startServer() throws Exception {
        serverKeys = KeyPairGenerator.getInstance("X25519").generateKeyPair();
        ledger = dir.resolve("ledger.txt");
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/key", exchange -> {
            byte[] body = Base64.getEncoder().encode(serverKeys.getPublic().getEncoded());
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/orders", exchange -> {
            int status;
            String reply;
            try {
                PublicKey clientKey = decodePublicKey(exchange.getRequestHeaders().getFirst("X-Client-Key"));
                byte[] nonce = Base64.getDecoder().decode(exchange.getRequestHeaders().getFirst("X-Nonce"));
                byte[] sealed = exchange.getRequestBody().readAllBytes();
                SecretKey key = deriveKey(serverKeys.getPrivate(), clientKey);
                String order = new String(ModernCryptoExample.decrypt(key, nonce, sealed), StandardCharsets.UTF_8);
                Files.writeString(ledger, order + "\n", java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
                accepted.add(order);
                status = 201;
                reply = "accepted " + order.strip();
            } catch (Exception e) {
                // A tampered or mis-keyed message ends up here (AEADBadTagException).
                status = 400;
                reply = "rejected: " + e.getClass().getSimpleName();
            }
            byte[] body = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** Stops the server. */
    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    /** Client side: fetch the server key, encrypt the order, POST it. */
    private HttpResponse<String> sendOrder(HttpClient client, String order, boolean tamper) throws Exception {
        PublicKey serverKey = decodePublicKey(HttpClientExample.get(client, base.resolve("/key")).body());
        KeyPair clientKeys = KeyPairGenerator.getInstance("X25519").generateKeyPair();
        SecretKey key = deriveKey(clientKeys.getPrivate(), serverKey);
        byte[] nonce = new byte[12];
        new java.security.SecureRandom().nextBytes(nonce); // fresh nonce per message
        byte[] sealed = ModernCryptoExample.encrypt(key, nonce, order.getBytes(StandardCharsets.UTF_8));
        if (tamper) {
            sealed[0] ^= 1;
        }
        HttpRequest request = HttpRequest.newBuilder(base.resolve("/orders"))
                .header("X-Client-Key", Base64.getEncoder().encodeToString(clientKeys.getPublic().getEncoded()))
                .header("X-Nonce", Base64.getEncoder().encodeToString(nonce))
                .POST(HttpRequest.BodyPublishers.ofByteArray(sealed))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** Orders travel encrypted, are decrypted by the server and land in the ledger file. */
    @Test
    void encryptedOrdersReachTheLedger() throws Exception {
        HttpClient client = HttpClientExample.newClient();
        assertEquals("accepted order-1: 2 books", sendOrder(client, "order-1: 2 books", false).body());
        assertEquals("accepted order-2: 1 lamp", sendOrder(client, "order-2: 1 lamp", false).body());
        assertEquals(List.of("order-1: 2 books", "order-2: 1 lamp"),
                Files.readString(ledger).lines().collect(java.util.stream.Collectors.toList()));
    }

    /** A tampered message is rejected by the AEAD tag and never reaches the ledger. */
    @Test
    void tamperedOrderIsRejected() throws Exception {
        HttpResponse<String> response = sendOrder(HttpClientExample.newClient(), "order-3", true);
        assertEquals(400, response.statusCode());
        assertEquals("rejected: AEADBadTagException", response.body());
        assertEquals(false, Files.exists(ledger));
    }

    /** The accepted orders can be traced with Flight Recorder events. */
    @Test
    void acceptedOrdersAreRecordedWithJfr() throws Exception {
        HttpClient client = HttpClientExample.newClient();
        sendOrder(client, "o-9", false);
        sendOrder(client, "o-7", false);
        assertEquals(List.of("o-7=1250", "o-9=1000"), FlightRecorderExample.recordOrders(new ArrayList<>(accepted)));
    }
}
