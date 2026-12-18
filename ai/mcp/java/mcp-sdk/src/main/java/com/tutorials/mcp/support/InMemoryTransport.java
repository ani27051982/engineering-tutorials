package com.tutorials.mcp.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCMessage;
import io.modelcontextprotocol.spec.McpServerSession;
import io.modelcontextprotocol.spec.McpServerTransport;
import io.modelcontextprotocol.spec.McpServerTransportProvider;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * An in-process transport pair: one {@link McpServerTransportProvider} and one
 * {@link McpClientTransport} wired to each other in memory. Unit tests and most demos use it, so they
 * exercise the real client and server code (handshake, sessions, request ids, timeouts) without a
 * process or a socket.
 *
 * <p>The SDK has no in-memory transport of its own, and the transport SPI is small, so this class
 * is also a good way to learn it:
 * <ul>
 *   <li>a <b>client transport</b> gets one handler in {@code connect(...)} and pushes every inbound
 *       message through it; the client session sends responses itself via {@code sendMessage};</li>
 *   <li>a <b>server transport provider</b> gets a session factory and creates one
 *       {@link McpServerSession} per connection; inbound messages go to {@code session.handle(...)}.</li>
 * </ul>
 *
 * <p>Every message is serialised to a JSON string and parsed again on the other side, exactly as on a
 * real wire. That catches serialisation bugs that a pass-the-object shortcut would hide, and it lets
 * {@link #wireLog()} record the conversation for golden files.
 *
 * <p>Threading: each direction has a buffered sink drained by its own single thread, so the order of
 * messages is preserved (progress notifications arrive before the final response, as on stdio) and a
 * blocking handler on one side never stalls the other.
 *
 * @author Animesh Kumar Dubey
 */
public final class InMemoryTransport {

    private final McpJsonMapper jsonMapper;

    private final List<String> wire = new CopyOnWriteArrayList<>();

    private final Server server = new Server();

    private final Client client = new Client();

    /** Creates a pair that uses the SDK's default JSON mapper. */
    public InMemoryTransport() {
        this(Json.mapper());
    }

    /**
     * Creates a pair.
     *
     * @param jsonMapper the mapper used on both ends
     */
    public InMemoryTransport(McpJsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * The server end: pass it to {@code McpServer.sync(...)}.
     *
     * @return the server transport provider
     */
    public McpServerTransportProvider serverProvider() {
        return server;
    }

    /**
     * The client end: pass it to {@code McpClient.sync(...)}.
     *
     * @return the client transport
     */
    public McpClientTransport clientTransport() {
        return client;
    }

    /**
     * Every message that crossed the pair, in order, as {@code "c->s <json>"} or {@code "s->c <json>"}.
     *
     * @return a live, thread-safe view
     */
    public List<String> wireLog() {
        return wire;
    }

    private String encode(String direction, JSONRPCMessage message) {
        try {
            String json = jsonMapper.writeValueAsString(message);
            wire.add(direction + " " + json);
            return json;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private JSONRPCMessage decode(String json) {
        try {
            return McpSchema.deserializeJsonRpcMessage(jsonMapper, json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** One direction of the pipe: a buffered sink plus the single thread that drains it. */
    private static final class Lane {

        private final Sinks.Many<String> sink = Sinks.many().unicast().onBackpressureBuffer();

        private final Scheduler scheduler;

        Lane(String name) {
            this.scheduler = Schedulers.newSingle(name, true);
        }

        void push(String json) {
            // busyLooping: two threads emitting at once must retry, not fail (Reactor sinks are not
            // thread-safe for concurrent emission).
            sink.emitNext(json, Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(1)));
        }

        void complete() {
            sink.tryEmitComplete();
        }

        void dispose() {
            scheduler.dispose();
        }
    }

    // ------------------------------------------------------------------------------------------
    // Server side
    // ------------------------------------------------------------------------------------------

    private final class Server implements McpServerTransportProvider {

        private final Lane toServer = new Lane("mcp-inmemory-to-server");

        private volatile McpServerSession session;

        @Override
        public void setSessionFactory(McpServerSession.Factory sessionFactory) {
            // One connection, one session (like stdio). An HTTP provider would create one per client.
            McpServerSession created = sessionFactory.create(new ServerSessionTransport());
            this.session = created;
            toServer.sink.asFlux()
                    .publishOn(toServer.scheduler)
                    .map(InMemoryTransport.this::decode)
                    .flatMap(created::handle)
                    .doFinally(signal -> toServer.dispose())
                    .subscribe();
        }

        @Override
        public Mono<Void> notifyClients(String method, Object params) {
            McpServerSession current = session;
            return current == null ? Mono.empty() : current.sendNotification(method, params);
        }

        @Override
        public Mono<Void> notifyClient(String sessionId, String method, Object params) {
            return notifyClients(method, params);
        }

        @Override
        public Mono<Void> closeGracefully() {
            McpServerSession current = session;
            return current == null ? Mono.empty() : current.closeGracefully();
        }
    }

    /** What the server session writes to: it lands on the client's lane. */
    private final class ServerSessionTransport implements McpServerTransport {

        @Override
        public Mono<Void> sendMessage(JSONRPCMessage message) {
            return Mono.fromRunnable(() -> client.toClient.push(encode("s->c", message)));
        }

        @Override
        public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
            return jsonMapper.convertValue(data, typeRef);
        }

        @Override
        public Mono<Void> closeGracefully() {
            return Mono.fromRunnable(client.toClient::complete);
        }
    }

    // ------------------------------------------------------------------------------------------
    // Client side
    // ------------------------------------------------------------------------------------------

    private final class Client implements McpClientTransport {

        private final Lane toClient = new Lane("mcp-inmemory-to-client");

        @Override
        public Mono<Void> connect(Function<Mono<JSONRPCMessage>, Mono<JSONRPCMessage>> handler) {
            return Mono.fromRunnable(() -> toClient.sink.asFlux()
                    .publishOn(toClient.scheduler)
                    .map(InMemoryTransport.this::decode)
                    .flatMap(message -> Mono.just(message).transform(handler))
                    .doFinally(signal -> toClient.dispose())
                    .subscribe());
        }

        @Override
        public Mono<Void> sendMessage(JSONRPCMessage message) {
            return Mono.fromRunnable(() -> server.toServer.push(encode("c->s", message)));
        }

        @Override
        public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
            return jsonMapper.convertValue(data, typeRef);
        }

        @Override
        public Mono<Void> closeGracefully() {
            return Mono.fromRunnable(() -> {
                server.toServer.complete();
                toClient.complete();
            });
        }
    }
}
