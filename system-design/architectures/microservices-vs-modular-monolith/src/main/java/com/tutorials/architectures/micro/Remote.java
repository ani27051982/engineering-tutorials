package com.tutorials.architectures.micro;

import com.tutorials.architectures.shared.DependencyException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.NoSuchElementException;

/**
 * Shared helpers of the remote API clients: turn a 4xx reply back into the exception the
 * in-process module would have thrown, so callers cannot tell the difference except by the
 * new failure modes ({@link DependencyException}).
 *
 * @author Animesh Kumar Dubey
 */
final class Remote {

    private Remote() {
    }

    static RpcClient.Reply ok(String service, RpcClient.Reply r) {
        if (r.ok()) {
            return r;
        }
        Object err = r.json().get("error");
        String msg = err == null ? "HTTP " + r.status() : err.toString();
        switch (r.status()) {
            case 400 -> throw new IllegalArgumentException(msg);
            case 404 -> throw new NoSuchElementException(msg);
            case 409 -> throw new IllegalStateException(msg);
            default -> throw new DependencyException(service, DependencyException.Kind.REJECTED, msg);
        }
    }

    /** Encodes one path segment (URLEncoder writes a space as "+", which only a query understands). */
    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
