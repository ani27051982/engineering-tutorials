package com.tutorials.controlplane.data;

import com.tutorials.controlplane.http.Http;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;

/**
 * Calls backends over HTTP. The headers of the call are built from what the gateway knows; nothing
 * that the client has sent gets through except method, path, query and body.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpBackendCaller implements BackendCaller {

    private final HttpClient http;

    /**
     * Creates the caller.
     *
     * @param connectMs how long to wait for a connection
     */
    public HttpBackendCaller(long connectMs) {
        this.http = Http.client(connectMs);
    }

    @Override
    public Http.Reply call(String address, HopSigner.Call call, String signature, long timeoutMs) throws Failed {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + address + call.target()))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .method(call.method(), HttpRequest.BodyPublishers.ofByteArray(call.body()))
                    .headers("X-Customer", call.customer(), "X-Plan", call.plan(), "X-Features", call.features(),
                            "X-Request-Id", call.requestId(), "X-Settings-Version", Long.toString(call.version()),
                            "X-Sent-At", Long.toString(call.at()), "X-Nonce", call.nonce(), "X-Signature", signature)
                    .build();
            HttpResponse<byte[]> r = Http.send(http, request);
            return new Http.Reply(r.statusCode(), r.headers().firstValue("Content-Type").orElse("text/plain"),
                    r.body(), Map.of());
        } catch (IOException e) {
            Why why = e instanceof ConnectException || e instanceof HttpConnectTimeoutException ? Why.NOT_SENT
                    : e instanceof HttpTimeoutException ? Why.TIMEOUT : Why.BROKEN;
            throw new Failed(why, address + ": " + e);
        } catch (IllegalArgumentException e) {
            // An address that cannot exist is a server that cannot be reached, so the next one is asked.
            throw new Failed(Why.NOT_SENT, address + ": " + e);
        }
    }
}
