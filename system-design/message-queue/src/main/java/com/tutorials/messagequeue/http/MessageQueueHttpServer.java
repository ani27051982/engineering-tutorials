package com.tutorials.messagequeue.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.messagequeue.Broker;
import com.tutorials.messagequeue.group.ConsumerGroup;
import com.tutorials.messagequeue.group.Delivery;
import com.tutorials.messagequeue.group.IllegalGenerationException;
import com.tutorials.messagequeue.group.MemberAssignment;
import com.tutorials.messagequeue.group.OffsetReset;
import com.tutorials.messagequeue.group.UnknownMemberException;
import com.tutorials.messagequeue.log.IndexLookup;
import com.tutorials.messagequeue.log.OffsetOutOfRangeException;
import com.tutorials.messagequeue.log.PartitionLog;
import com.tutorials.messagequeue.log.Record;
import com.tutorials.messagequeue.log.RecordMetadata;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.Topic;
import com.tutorials.messagequeue.log.TopicPartition;
import com.tutorials.messagequeue.queue.QueueStats;
import com.tutorials.messagequeue.queue.ReceivedMessage;
import com.tutorials.messagequeue.metrics.Counter;
import com.tutorials.messagequeue.metrics.Metrics;
import com.tutorials.messagequeue.queue.VisibilityQueue;
import com.tutorials.messagequeue.replication.Acks;
import com.tutorials.messagequeue.replication.LogEntry;
import com.tutorials.messagequeue.replication.PartitionUnavailableException;
import com.tutorials.messagequeue.replication.ProduceResult;
import com.tutorials.messagequeue.replication.ReplicatedPartition;
import com.tutorials.messagequeue.replication.ReplicationCluster;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * HTTP API for the broker (the service around the five examples).
 *
 * <p>Log and consumer groups:
 * <ul>
 *   <li>{@code POST /topics} {@code {"name":"orders","partitions":3}} (optional
 *       {@code segmentBytes}, {@code retentionBytes}, {@code retentionMs}) -> 201</li>
 *   <li>{@code GET /topics/{t}} - partitions with start/end offsets and segments</li>
 *   <li>{@code POST /topics/{t}/records} {@code {"key":"user-1","value":"..."}} -> 201 partition + offset</li>
 *   <li>{@code GET /topics/{t}/partitions/{p}/records?offset=0&max=10} - direct read; 416 if out of range</li>
 *   <li>{@code POST /groups} {@code {"groupId":"billing","topics":["orders"],"assignor":"range"}}
 *       (optional {@code sessionTimeoutMs}, {@code offsetReset}) -> 201</li>
 *   <li>{@code GET /groups/{g}} - generation, members, assignment, committed offsets</li>
 *   <li>{@code POST /groups/{g}/members} {@code {"memberId":"c1"}} - join, returns the assignment;
 *       joining again restarts the member at the committed offsets</li>
 *   <li>{@code GET /groups/{g}/members/{m}} - current assignment (also a heartbeat)</li>
 *   <li>{@code DELETE /groups/{g}/members/{m}} - leave</li>
 *   <li>{@code POST /groups/{g}/members/{m}/poll} {@code {"generation":1,"max":10}}</li>
 *   <li>{@code POST /groups/{g}/members/{m}/commit} {@code {"generation":1}} - commit positions, or
 *       only the {@code offsets} given ({@code {"orders-2":4}}, the next offset to read)</li>
 *   <li>{@code POST /groups/{g}/members/{m}/heartbeat} {@code {"generation":1}}</li>
 *   <li>{@code POST /admin/retention} - run retention now</li>
 * </ul>
 *
 * <p>SQS-style queues:
 * <ul>
 *   <li>{@code POST /queues} {@code {"name":"jobs","visibilityTimeoutMs":30000,"maxReceiveCount":3}} -> 201
 *       (also creates {@code jobs-dlq})</li>
 *   <li>{@code GET /queues/{q}} - visible, in-flight and moved-to-DLQ counts</li>
 *   <li>{@code POST /queues/{q}/messages} {@code {"body":"..."}} -> 201 message id</li>
 *   <li>{@code POST /queues/{q}/receive} {@code {"max":1}} (optional {@code visibilityTimeoutMs})</li>
 *   <li>{@code POST /queues/{q}/delete} {@code {"receiptHandle":"jobs-1#1"}}</li>
 *   <li>{@code POST /queues/{q}/visibility} {@code {"receiptHandle":"...","visibilityTimeoutMs":0}}</li>
 * </ul>
 *
 * <p>Going deeper (segment indexes, replication, observability):
 * <ul>
 *   <li>{@code GET /topics/{t}/partitions/{p}/offsets?timestamp=ms} - first offset at or after a time</li>
 *   <li>{@code GET /topics/{t}/partitions/{p}/index?offset=n} - segment file, index entry, records scanned</li>
 *   <li>{@code GET /cluster} - brokers, leaders per broker, under-replicated and offline partitions</li>
 *   <li>{@code POST /cluster/topics} {@code {"name":"payments","partitions":3,"replicationFactor":3,
 *       "minInsyncReplicas":2,"uncleanLeaderElection":false}} -> 201</li>
 *   <li>{@code GET /cluster/topics/{t}} - leader, epoch, ISR, high watermark, log end offsets</li>
 *   <li>{@code POST /cluster/topics/{t}/records} {@code {"key":"k","value":"v","acks":"all"}}
 *       (optional {@code partition}, {@code producerId}, {@code producerEpoch}, {@code sequence})</li>
 *   <li>{@code GET /cluster/topics/{t}/partitions/{p}/records?offset=0&max=10} - committed records only</li>
 *   <li>{@code POST /cluster/producers} - a new idempotent producer id</li>
 *   <li>{@code POST /cluster/replicate} - followers copy what is missing and report it</li>
 *   <li>{@code POST /cluster/brokers/{id}/crash}, {@code POST /cluster/brokers/{id}/restart}
 *       {@code {"diskLost":false}}, {@code POST /cluster/preferred-leaders}</li>
 *   <li>{@code GET /metrics} - Prometheus text format</li>
 * </ul>
 * Every response written here carries an {@code X-Request-Id} header (the caller's, or a
 * new one) and every request that gets here is logged as one JSON line with that id. (The
 * JDK server refuses a malformed request line itself, with a bare 400.)
 *
 * <p>Status codes: 400 bad input, 404 unknown topic/group/member/queue, 409 already
 * exists or stale generation (body has {@code currentGeneration}) or a rejected producer
 * sequence or epoch, 413 body over {@link #MAX_BODY_BYTES}, 416 offset out of range, 500
 * unexpected error (details only in the log), 503 partition offline or not enough in-sync
 * replicas, 504 {@code acks=all} not confirmed by the followers (which cannot happen while
 * the followers fetch inside the produce call, as they do here).
 *
 * @author Animesh Kumar Dubey
 */
public final class MessageQueueHttpServer {

    /** Largest request body accepted, 1 MiB (Kafka's default record limit is about the same). */
    public static final int MAX_BODY_BYTES = 1 << 20;

    /** A request that has not arrived completely after this many seconds is cut off. */
    static final int MAX_REQUEST_SECONDS = 10;

    static {
        // The JDK server sends headers and body in two writes; with Nagle's algorithm on,
        // the second waits for the client's delayed ACK (about 40 ms per request).
        if (System.getProperty("sun.net.httpserver.nodelay") == null) {
            System.setProperty("sun.net.httpserver.nodelay", "true");
        }
        // By default the JDK server waits forever for a body that was announced and never
        // sent, and eight such clients would hold all eight request threads.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", String.valueOf(MAX_REQUEST_SECONDS));
        }
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final Broker broker;
    private final Metrics metrics = new Metrics();
    private final Consumer<String> log;
    private final AtomicLong requestIds = new AtomicLong();
    private final Counter recordsFetched;

    /**
     * Creates and binds (but does not start) a server that writes no log lines.
     *
     * @param port   TCP port on 127.0.0.1; 0 picks a free one
     * @param broker the broker to serve
     * @throws IOException if the port cannot be bound
     */
    public MessageQueueHttpServer(int port, Broker broker) throws IOException {
        this(port, broker, line -> { });
    }

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port   TCP port on 127.0.0.1; 0 picks a free one
     * @param broker the broker to serve
     * @param log    receives one structured JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public MessageQueueHttpServer(int port, Broker broker, Consumer<String> log) throws IOException {
        this.broker = broker;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.createContext("/", this::route);
        this.recordsFetched = metrics.counter("mq_records_fetched_total", "Records returned to consumers");
        registerGauges();
    }

    private void registerGauges() {
        ReplicationCluster cluster = broker.cluster();
        metrics.gauge("mq_under_replicated_partitions",
                "Replicated partitions whose ISR is smaller than the replica set", cluster::underReplicatedPartitions);
        metrics.gauge("mq_offline_partitions", "Replicated partitions with no leader", cluster::offlinePartitions);
        metrics.gauge("mq_consumer_lag", "Records not yet committed by a consumer group, per partition", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (ConsumerGroup g : broker.groups().values()) {
                for (String t : g.topics()) {
                    for (PartitionLog p : broker.topic(t).partitions()) {
                        out.add(new Metrics.Sample(labels("group", g.groupId(), "partition", p.id().toString()),
                                g.lag(p.id())));
                    }
                }
            }
            return out;
        });
        metrics.gauge("mq_log_end_offset", "Next offset of each unreplicated partition", () -> {
            List<Metrics.Sample> out = new ArrayList<>();
            for (Topic t : broker.topics().values()) {
                for (PartitionLog p : t.partitions()) {
                    out.add(new Metrics.Sample(labels("partition", p.id().toString()), p.logEndOffset()));
                }
            }
            return out;
        });
    }

    private static Map<String, String> labels(String... pairs) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put(pairs[i], pairs[i + 1]);
        }
        return m;
    }

    /** @return the registry behind {@code GET /metrics} */
    public Metrics metrics() {
        return metrics;
    }

    /** Starts accepting requests on a background thread pool. */
    public void start() {
        server.start();
    }

    /** Stops the server immediately and releases its threads. */
    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    /** @return the bound port (useful when constructed with port 0) */
    public int port() {
        return server.getAddress().getPort();
    }

    /**
     * Per-request state. HttpExchange attributes are NOT per request on JDK 21: they
     * live in the shared HttpContext, so two concurrent requests overwrite each
     * other's start time (that produced negative latencies under load). Each request
     * is handled start to finish on one executor thread, so a ThreadLocal is safe.
     */
    private static final class RequestState {
        final long started = System.nanoTime();
        String requestId;
        Integer status;
        Throwable failure;
    }

    /** The request body is larger than {@link #MAX_BODY_BYTES}. */
    private static final class BodyTooLargeException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private final ThreadLocal<RequestState> current = new ThreadLocal<>();

    private void route(HttpExchange exchange) throws IOException {
        RequestState state = new RequestState();
        current.set(state);
        String requestId = exchange.getRequestHeaders().getFirst("X-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._-]{1,64}")) {
            requestId = String.format("req-%06d", requestIds.incrementAndGet());
        }
        state.requestId = requestId;
        exchange.getResponseHeaders().set("X-Request-Id", requestId);
        // Not try-with-resources: that would close the exchange before a catch block can answer.
        try {
            handle(exchange, exchange.getRequestMethod(), exchange.getRequestURI().getPath());
        } catch (IOException gone) {
            if (state.status == null) {
                // The body did not arrive: the client went away or was cut off after
                // MAX_REQUEST_SECONDS. Nobody is left to answer, so this is only logged.
                observe(exchange, 408);
            }
        } catch (RuntimeException | Error unexpected) {
            state.failure = unexpected;
            if (state.status != null) {
                throw unexpected; // the answer is already on its way
            }
            send(exchange, 500, error("internal error"));
        } finally {
            exchange.close();
            current.remove();
        }
    }

    /**
     * Records metrics and writes the log line for a request. Called just before the
     * response goes out, so a client that reads {@code /metrics} right after its own
     * request always sees that request counted.
     */
    private void observe(HttpExchange exchange, int status) {
        RequestState state = current.get();
        state.status = status;
        long micros = (System.nanoTime() - state.started) / 1000;
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String op = operation(method, path);
        metrics.histogram("mq_request_latency_seconds", "HTTP request latency by operation", "op", op)
                .record(micros);
        String result = status < 400 ? "ok" : "error";
        if (op.equals("produce")) {
            metrics.counter("mq_produce_requests_total", "Produce requests by result", "result", result).inc();
        } else if (op.equals("fetch")) {
            metrics.counter("mq_fetch_requests_total", "Fetch and poll requests by result", "result", result).inc();
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", Instant.ofEpochMilli(broker.clock().millis()).toString());
        line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
        line.put("msg", "request");
        line.put("requestId", state.requestId);
        line.put("method", method);
        line.put("path", path);
        line.put("op", op);
        line.put("status", status);
        line.put("latencyMs", micros / 1000.0);
        if (state.failure != null) {
            line.put("exception", state.failure.toString());
        }
        log.accept(Json.write(line));
    }

    /** produce, fetch or admin: the label of the latency histogram and the request counters. */
    static String operation(String method, String path) {
        String[] p = segments(path);
        if (method.equals("POST") && p.length >= 4 && p[p.length - 1].equals("records")) {
            return "produce";
        }
        if (method.equals("GET") && p.length >= 6 && p[p.length - 1].equals("records")) {
            return "fetch";
        }
        if (method.equals("POST") && p.length == 6 && p[1].equals("groups") && p[5].equals("poll")) {
            return "fetch";
        }
        return "admin";
    }

    /**
     * The path between its slashes, without trailing ones; element 0 is the empty text before
     * the first slash. A loop, because the regular expression {@code /+$} takes quadratic
     * time on a long run of slashes in the middle of a path.
     */
    private static String[] segments(String path) {
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') {
            end--;
        }
        return path.substring(0, end).split("/");
    }

    private void handle(HttpExchange exchange, String method, String path) throws IOException {
        String[] p = segments(path);
        try {
            if (p.length < 2) {
                send(exchange, 404, error("unknown route"));
                return;
            }
            switch (p[1]) {
                case "topics" -> topics(exchange, method, p);
                case "groups" -> groups(exchange, method, p);
                case "queues" -> queues(exchange, method, p);
                case "cluster" -> cluster(exchange, method, p);
                case "metrics" -> {
                    if (p.length == 2 && method.equals("GET")) {
                        sendText(exchange, 200, metrics.scrape());
                    } else {
                        send(exchange, 404, error("unknown route"));
                    }
                }
                case "admin" -> {
                    if (p.length == 3 && p[2].equals("retention") && method.equals("POST")) {
                        send(exchange, 200, Map.of("segmentsDeleted", broker.applyRetention()));
                    } else {
                        send(exchange, 404, error("unknown route"));
                    }
                }
                default -> send(exchange, 404, error("unknown route"));
            }
        } catch (IllegalGenerationException stale) {
            Map<String, Object> body = error(stale.getMessage());
            body.put("currentGeneration", stale.currentGeneration());
            send(exchange, 409, body);
        } catch (UnknownMemberException | NoSuchElementException missing) {
            send(exchange, 404, error(missing.getMessage()));
        } catch (OffsetOutOfRangeException range) {
            Map<String, Object> body = error(range.getMessage());
            body.put("logStartOffset", range.logStartOffset());
            body.put("logEndOffset", range.logEndOffset());
            send(exchange, 416, body);
        } catch (BodyTooLargeException tooLarge) {
            send(exchange, 413, error("the body is larger than " + MAX_BODY_BYTES + " bytes"));
        } catch (PartitionUnavailableException offline) {
            send(exchange, 503, error(offline.getMessage()));
        } catch (IllegalStateException conflict) {
            send(exchange, 409, error(conflict.getMessage()));
        } catch (IllegalArgumentException | ClassCastException badInput) {
            send(exchange, 400, error(badInput.getMessage()));
        }
    }

    // ---------------------------------------------------------------- topics

    private void topics(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2 && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            RetentionPolicy policy = new RetentionPolicy(
                    optionalInt(body, "segmentBytes", 1_048_576),
                    optionalLong(body, "retentionBytes", RetentionPolicy.UNLIMITED),
                    optionalLong(body, "retentionMs", RetentionPolicy.UNLIMITED));
            Topic t = broker.createTopic(requireString(body, "name"), requireInt(body, "partitions"), policy);
            send(ex, 201, topicJson(t));
        } else if (p.length == 2 && method.equals("GET")) {
            send(ex, 200, broker.topics().values().stream().map(MessageQueueHttpServer::topicJson).toList());
        } else if (p.length == 3 && method.equals("GET")) {
            send(ex, 200, topicJson(broker.topic(p[2])));
        } else if (p.length == 4 && p[3].equals("records") && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            Object key = body.get("key");
            if (key != null && !(key instanceof String)) {
                throw new IllegalArgumentException("key must be a string or null");
            }
            RecordMetadata meta = broker.produce(p[2], (String) key, requireString(body, "value"));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("topic", meta.partition().topic());
            out.put("partition", meta.partition().partition());
            out.put("offset", meta.offset());
            out.put("timestamp", meta.timestamp());
            send(ex, 201, out);
        } else if (p.length == 6 && p[3].equals("partitions") && p[5].equals("records") && method.equals("GET")) {
            Map<String, String> q = query(ex);
            int partition = parseInt(p[4], "partition");
            long offset = parseLong(q.getOrDefault("offset", "0"), "offset");
            int max = parseInt(q.getOrDefault("max", "100"), "max");
            List<Record> records = broker.fetch(p[2], partition, offset, max);
            recordsFetched.add(records.size());
            send(ex, 200, records.stream().map(MessageQueueHttpServer::recordJson).toList());
        } else if (p.length == 6 && p[3].equals("partitions") && p[5].equals("offsets") && method.equals("GET")) {
            long ts = parseLong(query(ex).getOrDefault("timestamp", ""), "timestamp");
            PartitionLog log = broker.topic(p[2]).partition(parseInt(p[4], "partition"));
            var found = log.offsetForTimestamp(ts);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("timestamp", ts);
            out.put("offset", found.isPresent() ? found.getAsLong() : null);
            out.put("logEndOffset", log.logEndOffset());
            send(ex, 200, out);
        } else if (p.length == 6 && p[3].equals("partitions") && p[5].equals("index") && method.equals("GET")) {
            long offset = parseLong(query(ex).getOrDefault("offset", ""), "offset");
            IndexLookup l = broker.topic(p[2]).partition(parseInt(p[4], "partition")).lookup(offset);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("offset", l.offset());
            out.put("segmentFile", l.segmentFile());
            out.put("indexedOffset", l.indexedOffset());
            out.put("indexedPosition", l.indexedPosition());
            out.put("position", l.position());
            out.put("recordsScanned", l.recordsScanned());
            send(ex, 200, out);
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    // ---------------------------------------------------------------- groups

    private void groups(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2 && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            if (!(body.get("topics") instanceof List<?> list) || list.isEmpty()) {
                throw new IllegalArgumentException("topics must be a non-empty list");
            }
            List<String> topics = list.stream().map(o -> {
                if (!(o instanceof String s)) {
                    throw new IllegalArgumentException("topics must be strings");
                }
                return s;
            }).toList();
            String assignor = body.get("assignor") instanceof String s ? s : "range";
            String reset = body.get("offsetReset") instanceof String s ? s : "earliest";
            ConsumerGroup g = broker.createGroup(requireString(body, "groupId"), topics, assignor,
                    Duration.ofMillis(optionalLong(body, "sessionTimeoutMs", 10_000)),
                    OffsetReset.valueOf(reset.toUpperCase(Locale.ROOT)));
            send(ex, 201, groupJson(g));
            return;
        }
        if (p.length < 3) {
            send(ex, 404, error("unknown route"));
            return;
        }
        ConsumerGroup g = broker.group(p[2]);
        if (p.length == 3 && method.equals("GET")) {
            send(ex, 200, groupJson(g));
        } else if (p.length == 4 && p[3].equals("members") && method.equals("POST")) {
            send(ex, 200, assignmentJson(g.join(requireString(body(ex), "memberId"))));
        } else if (p.length == 5 && p[3].equals("members") && method.equals("GET")) {
            send(ex, 200, assignmentJson(g.assignment(p[4])));
        } else if (p.length == 5 && p[3].equals("members") && method.equals("DELETE")) {
            g.leave(p[4]);
            send(ex, 200, Map.of("left", p[4], "generation", g.generation()));
        } else if (p.length == 6 && p[3].equals("members") && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            int generation = requireInt(body, "generation");
            switch (p[5]) {
                case "poll" -> {
                    List<Delivery> batch = g.poll(p[4], generation, optionalInt(body, "max", 100));
                    recordsFetched.add(batch.size());
                    send(ex, 200, batch.stream().map(d -> {
                        Map<String, Object> m = recordJson(d.record());
                        m.put("partition", d.partition().toString());
                        return m;
                    }).toList());
                }
                case "commit" -> {
                    if (body.containsKey("offsets")) {
                        Map<TopicPartition, Long> offsets = explicitOffsets(body.get("offsets"));
                        g.commit(p[4], generation, offsets);
                        send(ex, 200, offsetsJson(offsets));
                    } else {
                        send(ex, 200, offsetsJson(g.commit(p[4], generation)));
                    }
                }
                case "heartbeat" -> {
                    g.heartbeat(p[4], generation);
                    send(ex, 200, Map.of("generation", g.generation()));
                }
                default -> send(ex, 404, error("unknown route"));
            }
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    // ---------------------------------------------------------------- queues

    private void queues(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2 && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            VisibilityQueue q = broker.createQueue(requireString(body, "name"),
                    Duration.ofMillis(optionalLong(body, "visibilityTimeoutMs", 30_000)),
                    optionalInt(body, "maxReceiveCount", 0));
            send(ex, 201, queueJson(q));
            return;
        }
        if (p.length < 3) {
            send(ex, 404, error("unknown route"));
            return;
        }
        VisibilityQueue q = broker.queue(p[2]);
        if (p.length == 3 && method.equals("GET")) {
            send(ex, 200, queueJson(q));
        } else if (p.length == 4 && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            switch (p[3]) {
                case "messages" -> send(ex, 201, Map.of("messageId", q.send(requireString(body, "body"))));
                case "receive" -> {
                    int max = optionalInt(body, "max", 1);
                    List<ReceivedMessage> got = body.containsKey("visibilityTimeoutMs")
                            ? q.receive(max, Duration.ofMillis(requireLong(body, "visibilityTimeoutMs")))
                            : q.receive(max);
                    send(ex, 200, got.stream().map(MessageQueueHttpServer::messageJson).toList());
                }
                case "delete" -> send(ex, 200, Map.of("deleted", q.delete(requireString(body, "receiptHandle"))));
                case "visibility" -> send(ex, 200, Map.of("changed", q.changeVisibility(
                        requireString(body, "receiptHandle"),
                        Duration.ofMillis(requireLong(body, "visibilityTimeoutMs")))));
                default -> send(ex, 404, error("unknown route"));
            }
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    // ---------------------------------------------------------------- replicated cluster

    private void cluster(HttpExchange ex, String method, String[] p) throws IOException {
        ReplicationCluster c = broker.cluster();
        if (p.length == 2 && method.equals("GET")) {
            Map<String, Object> out = new LinkedHashMap<>();
            List<Object> brokers = new ArrayList<>();
            Map<Integer, Integer> leaders = c.leadersPerBroker();
            for (int b = 0; b < c.brokerCount(); b++) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", b);
                m.put("alive", c.isAlive(b));
                m.put("leaderOf", leaders.get(b));
                brokers.add(m);
            }
            out.put("brokers", brokers);
            out.put("underReplicatedPartitions", c.underReplicatedPartitions());
            out.put("offlinePartitions", c.offlinePartitions());
            out.put("topics", c.topicNames());
            send(ex, 200, out);
        } else if (p.length == 3 && p[2].equals("topics") && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            String name = requireString(body, "name");
            c.createTopic(name, requireInt(body, "partitions"),
                    optionalInt(body, "replicationFactor", 3), optionalInt(body, "minInsyncReplicas", 2),
                    Boolean.TRUE.equals(body.get("uncleanLeaderElection")),
                    optionalLong(body, "replicaLagMs", ReplicationCluster.DEFAULT_REPLICA_LAG_MS));
            send(ex, 201, clusterTopicJson(c, name));
        } else if (p.length == 4 && p[2].equals("topics") && method.equals("GET")) {
            send(ex, 200, clusterTopicJson(c, p[3]));
        } else if (p.length == 5 && p[2].equals("topics") && p[4].equals("records") && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            Object key = body.get("key");
            if (key != null && !(key instanceof String)) {
                throw new IllegalArgumentException("key must be a string or null");
            }
            Acks acks = Acks.parse(body.get("acks") == null ? "all" : String.valueOf(body.get("acks")));
            String value = requireString(body, "value");
            long producerId = optionalLong(body, "producerId", ReplicationCluster.NO_PRODUCER_ID);
            int epoch = optionalInt(body, "producerEpoch", 0);
            if (epoch < 0 || epoch > Short.MAX_VALUE) {
                throw new IllegalArgumentException("producerEpoch must be between 0 and " + Short.MAX_VALUE);
            }
            int sequence = optionalInt(body, "sequence", 0);
            ProduceResult r = body.containsKey("partition")
                    ? c.produceTo(p[3], requireInt(body, "partition"), (String) key, value, acks, producerId,
                            (short) epoch, sequence)
                    : c.produce(p[3], (String) key, value, acks, producerId, (short) epoch, sequence);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("partition", r.partition().toString());
            out.put("acks", acks.label());
            out.put("error", r.ok() ? null : r.error().name());
            out.put("offset", r.offset());
            out.put("duplicate", r.duplicate());
            out.put("highWatermark", r.highWatermark());
            int status = switch (r.error()) {
                case NONE -> 201;
                case NOT_ENOUGH_REPLICAS, LEADER_NOT_AVAILABLE, NOT_LEADER_OR_FOLLOWER -> 503;
                case OUT_OF_ORDER_SEQUENCE, INVALID_PRODUCER_EPOCH -> 409;
                case REQUEST_TIMED_OUT -> 504;
            };
            send(ex, status, out);
        } else if (p.length == 7 && p[2].equals("topics") && p[4].equals("partitions") && p[6].equals("records")
                && method.equals("GET")) {
            Map<String, String> q = query(ex);
            List<LogEntry> records = c.partition(p[3], parseInt(p[5], "partition"))
                    .consumerFetch(parseLong(q.getOrDefault("offset", "0"), "offset"),
                            parseInt(q.getOrDefault("max", "100"), "max"));
            recordsFetched.add(records.size());
            send(ex, 200, records.stream().map(e -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("offset", e.offset());
                m.put("leaderEpoch", e.leaderEpoch());
                m.put("key", e.key());
                m.put("value", e.value());
                return m;
            }).toList());
        } else if (p.length == 3 && p[2].equals("producers") && method.equals("POST")) {
            send(ex, 201, ordered("producerId", c.initProducerId(), "producerEpoch", 0));
        } else if (p.length == 3 && p[2].equals("replicate") && method.equals("POST")) {
            send(ex, 200, ordered("recordsCopied", c.replicate(),
                    "underReplicatedPartitions", c.underReplicatedPartitions()));
        } else if (p.length == 3 && p[2].equals("preferred-leaders") && method.equals("POST")) {
            int moved = c.electPreferredLeaders();
            send(ex, 200, ordered("leadersMoved", moved, "leadersPerBroker", List.copyOf(c.leadersPerBroker().values())));
        } else if (p.length == 5 && p[2].equals("brokers") && method.equals("POST")) {
            int id = parseInt(p[3], "broker");
            switch (p[4]) {
                case "crash" -> c.crash(id);
                case "restart" -> c.restart(id, Boolean.TRUE.equals(body(ex).get("diskLost")));
                default -> {
                    send(ex, 404, error("unknown route"));
                    return;
                }
            }
            send(ex, 200, ordered("broker", id, "alive", c.isAlive(id),
                    "underReplicatedPartitions", c.underReplicatedPartitions(),
                    "offlinePartitions", c.offlinePartitions()));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private static Map<String, Object> ordered(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((String) pairs[i], pairs[i + 1]);
        }
        return m;
    }

    private static Map<String, Object> clusterTopicJson(ReplicationCluster c, String topic) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", topic);
        m.put("partitions", c.topic(topic).stream().map(ReplicatedPartition::describe).toList());
        return m;
    }

    // ---------------------------------------------------------------- JSON shapes

    /**
     * JSON shape of a topic with its partitions.
     *
     * @param t the topic
     * @return an ordered map ready for {@link Json#write}
     */
    public static Map<String, Object> topicJson(Topic t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", t.name());
        m.put("partitions", t.partitions().stream().map(MessageQueueHttpServer::partitionJson).toList());
        return m;
    }

    /**
     * JSON shape of a partition's offsets and segments (also used by the golden files).
     *
     * @param log the partition
     * @return an ordered map ready for {@link Json#write}
     */
    public static Map<String, Object> partitionJson(PartitionLog log) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("partition", log.id().partition());
        m.put("logStartOffset", log.logStartOffset());
        m.put("logEndOffset", log.logEndOffset());
        m.put("bytes", log.bytes());
        m.put("segments", log.segmentBaseOffsets());
        return m;
    }

    /**
     * JSON shape of a record.
     *
     * @param r the record
     * @return an ordered map ready for {@link Json#write}
     */
    public static Map<String, Object> recordJson(Record r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("offset", r.offset());
        m.put("timestamp", r.timestamp());
        m.put("key", r.key());
        m.put("value", r.value());
        return m;
    }

    /**
     * JSON shape of a group.
     *
     * @param g the group
     * @return an ordered map ready for {@link Json#write}
     */
    public static Map<String, Object> groupJson(ConsumerGroup g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("groupId", g.groupId());
        m.put("topics", g.topics());
        m.put("assignor", g.assignorName());
        m.put("generation", g.generation());
        m.put("members", g.members());
        Map<String, Object> assignment = new LinkedHashMap<>();
        g.currentAssignment().forEach((member, tps) -> assignment.put(member, tps.stream().map(Object::toString).toList()));
        m.put("assignment", assignment);
        m.put("committed", offsetsJson(g.committedOffsets()));
        return m;
    }

    private static Map<String, Object> assignmentJson(MemberAssignment a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("memberId", a.memberId());
        m.put("generation", a.generation());
        m.put("partitions", a.partitions().stream().map(Object::toString).toList());
        return m;
    }

    private static Map<String, Object> offsetsJson(Map<TopicPartition, Long> offsets) {
        Map<String, Object> m = new LinkedHashMap<>();
        offsets.forEach((tp, o) -> m.put(tp.toString(), o));
        return m;
    }

    private static Map<String, Object> queueJson(VisibilityQueue q) {
        QueueStats s = q.stats();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", q.name());
        m.put("visibilityTimeoutMs", q.visibilityTimeout().toMillis());
        m.put("maxReceiveCount", q.maxReceiveCount());
        m.put("deadLetterQueue", q.deadLetterQueue().map(VisibilityQueue::name).orElse(null));
        m.put("visible", s.visible());
        m.put("inFlight", s.inFlight());
        m.put("movedToDeadLetter", s.movedToDeadLetter());
        return m;
    }

    private static Map<String, Object> messageJson(ReceivedMessage r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("messageId", r.messageId());
        m.put("receiptHandle", r.receiptHandle());
        m.put("body", r.body());
        m.put("receiveCount", r.receiveCount());
        return m;
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw new BodyTooLargeException();
            }
            return Json.parseObject(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    /** Reads {@code {"orders-2":4}}: partition to the next offset to read. */
    private static Map<TopicPartition, Long> explicitOffsets(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("offsets must be an object like {\"orders-2\":4}");
        }
        Map<TopicPartition, Long> out = new LinkedHashMap<>();
        map.forEach((name, offset) -> {
            String tp = (String) name;
            int dash = tp.lastIndexOf('-');
            if (dash < 1 || !(offset instanceof Long next)) {
                throw new IllegalArgumentException("offsets must be an object like {\"orders-2\":4}");
            }
            out.put(new TopicPartition(tp.substring(0, dash), parseInt(tp.substring(dash + 1), "partition")), next);
        });
        return out;
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            out.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return out;
    }

    private static String requireString(Map<String, Object> body, String field) {
        if (body.get(field) instanceof String value && !value.isBlank()) {
            return value;
        }
        throw new IllegalArgumentException(field + " is required");
    }

    private static long requireLong(Map<String, Object> body, String field) {
        if (body.get(field) instanceof Long value) {
            return value;
        }
        throw new IllegalArgumentException(field + " must be a whole number");
    }

    private static long optionalLong(Map<String, Object> body, String field, long fallback) {
        return body.containsKey(field) ? requireLong(body, field) : fallback;
    }

    private static int requireInt(Map<String, Object> body, String field) {
        long value = requireLong(body, field);
        // A plain cast would keep only the low 32 bits: generation 4294967297 would be 1.
        if (value != (int) value) {
            throw new IllegalArgumentException(field + " is out of range");
        }
        return (int) value;
    }

    private static int optionalInt(Map<String, Object> body, String field, int fallback) {
        return body.containsKey(field) ? requireInt(body, field) : fallback;
    }

    private static int parseInt(String s, String what) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " must be a whole number");
        }
    }

    private static long parseLong(String s, String what) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " must be a whole number");
        }
    }

    private void sendText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        observe(exchange, status);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        observe(exchange, status);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return body;
    }
}
