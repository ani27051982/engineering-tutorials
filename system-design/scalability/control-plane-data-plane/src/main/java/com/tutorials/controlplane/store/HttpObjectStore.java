package com.tutorials.controlplane.store;

import com.tutorials.controlplane.http.Http;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * The object store of another process, over HTTP. Every call has a timeout and is made once. If it
 * fails, the next round comes soon anyway, and nobody asks more often because something is broken.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpObjectStore implements ObjectStore {

    private final HttpClient http;
    private final Supplier<String> address;
    private final String password;
    private final Duration timeout;
    private final AtomicLong calls = new AtomicLong();

    /**
     * Creates the client.
     *
     * @param address   where the store is now, {@code host:port}
     * @param password  see {@link StoreRights}
     * @param timeoutMs how long to wait for an answer
     */
    public HttpObjectStore(Supplier<String> address, String password, long timeoutMs) {
        this.address = address;
        this.password = password;
        this.http = Http.client(timeoutMs);
        this.timeout = Duration.ofMillis(timeoutMs);
    }

    /** @return calls so far, the ones that failed included */
    public long calls() {
        return calls.get();
    }

    private HttpResponse<byte[]> call(String method, String path, byte[] body, String... headers)
            throws StoreException {
        calls.incrementAndGet();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://" + address.get() + "/" + path))
                .timeout(timeout).header("Authorization", "Bearer " + password)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        try {
            HttpResponse<byte[]> r = Http.send(http, request.build());
            if (r.statusCode() >= 400 && r.statusCode() != 404 && r.statusCode() != 412) {
                throw new StoreException("the object store says " + r.statusCode());
            }
            return r;
        } catch (StoreException e) {
            throw e;
        } catch (IOException e) {
            throw new StoreException("the object store does not answer: " + e);
        }
    }

    @Override
    public Optional<StoredObject> get(String name) throws StoreException {
        HttpResponse<byte[]> r = call("GET", "objects/" + name, new byte[0]);
        return r.statusCode() == 404 ? Optional.empty()
                : Optional.of(new StoredObject(r.body(), r.headers().firstValue("ETag").orElse("")));
    }

    @Override
    public void put(String name, byte[] bytes) throws StoreException {
        call("PUT", "objects/" + name, bytes);
    }

    @Override
    public boolean putIf(String name, byte[] bytes, String tag) throws StoreException {
        HttpResponse<byte[]> r = tag == null ? call("PUT", "objects/" + name, bytes, "If-None-Match", "*")
                : call("PUT", "objects/" + name, bytes, "If-Match", tag);
        return r.statusCode() != 412;
    }

    @Override
    public List<String> list(String prefix) throws StoreException {
        return new String(call("GET", "list/" + prefix, new byte[0]).body(), StandardCharsets.UTF_8)
                .lines().toList();
    }

    @Override
    public void delete(String name) throws StoreException {
        call("DELETE", "objects/" + name, new byte[0]);
    }
}
