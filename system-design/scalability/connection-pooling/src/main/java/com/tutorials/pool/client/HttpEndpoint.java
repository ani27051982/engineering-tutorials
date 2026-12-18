// Author: Animesh Kumar Dubey
package com.tutorials.pool.client;

import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.wire.Backend;
import com.tutorials.pool.wire.Conn;
import com.tutorials.pool.wire.Query;
import com.tutorials.pool.wire.QueryResult;
import java.util.function.Consumer;

/**
 * A downstream HTTPS service, for the HTTP client side of pooling. Opening a connection
 * costs a TCP round trip plus the TLS round trips (1 for TLS 1.3) plus the server's
 * handshake CPU; a request costs one round trip plus the server's time. A keep-alive pool
 * (max connections per route) pays the handshake once per connection instead of once per
 * request.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpEndpoint implements Backend {

    private final Scheduler s;
    private final String name;
    private final long rttMicros;
    private final int tlsRoundTrips;
    private final long handshakeCpuMicros;
    private long handshakes;
    private long requests;
    private int open;
    private int peakOpen;
    private long nextId;

    /**
     * @param s                  the clock
     * @param name               route name, for example {@code payments.internal:443}
     * @param rttMicros          network round trip
     * @param tlsRoundTrips      1 for TLS 1.3, 2 for TLS 1.2
     * @param handshakeCpuMicros server CPU for the key exchange
     */
    public HttpEndpoint(Scheduler s, String name, long rttMicros, int tlsRoundTrips, long handshakeCpuMicros) {
        this.s = s;
        this.name = name;
        this.rttMicros = rttMicros;
        this.tlsRoundTrips = tlsRoundTrips;
        this.handshakeCpuMicros = handshakeCpuMicros;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Scheduler scheduler() {
        return s;
    }

    /** @return time to open one connection on an idle path */
    public long handshakeMicros() {
        return rttMicros * (1 + tlsRoundTrips) + handshakeCpuMicros;
    }

    @Override
    public void open(Consumer<Conn> ok, Consumer<String> failed) {
        handshakes++;
        s.schedule(handshakeMicros(), () -> {
            open++;
            peakOpen = Math.max(peakOpen, open);
            ok.accept(new Conn(name + "#" + (++nextId), this, s.now()));
        });
    }

    @Override
    public void execute(Conn c, Query q, Consumer<QueryResult> done) {
        requests++;
        s.schedule(rttMicros + q.ioMicros(), () -> done.accept(QueryResult.ok(200L, 0, name)));
    }

    @Override
    public void close(Conn c) {
        if (!c.closed) {
            c.closed = true;
            open--;
        }
    }

    /** @return TLS handshakes done */
    public long handshakes() {
        return handshakes;
    }

    /** @return requests served */
    public long requests() {
        return requests;
    }

    /** @return the most connections open at once */
    public int peakOpen() {
        return peakOpen;
    }
}
