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
import com.tutorials.messagequeue.log.OffsetOutOfRangeException;
import com.tutorials.messagequeue.log.PartitionLog;
import com.tutorials.messagequeue.log.Record;
import com.tutorials.messagequeue.log.RecordMetadata;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.Topic;
import com.tutorials.messagequeue.log.TopicPartition;
import com.tutorials.messagequeue.queue.QueueStats;
import com.tutorials.messagequeue.queue.ReceivedMessage;
import com.tutorials.messagequeue.queue.VisibilityQueue;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
 *   <li>{@code GET /groups/{g}} - generation, members, assignment, committed offsets, lag</li>
 *   <li>{@code POST /groups/{g}/members} {@code {"memberId":"c1"}} - join, returns the assignment</li>
 *   <li>{@code GET /groups/{g}/members/{m}} - current assignment (also a heartbeat)</li>
 *   <li>{@code DELETE /groups/{g}/members/{m}} - leave</li>
 *   <li>{@code POST /groups/{g}/members/{m}/poll} {@code {"generation":1,"max":10}}</li>
 *   <li>{@code POST /groups/{g}/members/{m}/commit} {@code {"generation":1}} - commit positions</li>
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
 * <p>Status codes: 400 bad input, 404 unknown topic/group/member/queue, 409 already
 * exists or stale generation (body has {@code currentGeneration}), 416 offset out of range.
 *
 * @author Animesh Kumar Dubey
 */
public final class MessageQueueHttpServer {

    private final HttpServer server;
    private final ExecutorService executor;
    private final Broker broker;

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port   TCP port on 127.0.0.1; 0 picks a free one
     * @param broker the broker to serve
     * @throws IOException if the port cannot be bound
     */
    public MessageQueueHttpServer(int port, Broker broker) throws IOException {
        this.broker = broker;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.createContext("/", this::route);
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

    private void route(HttpExchange exchange) throws IOException {
        try (exchange) {
            String[] p = exchange.getRequestURI().getPath().replaceAll("/+$", "").split("/");
            String method = exchange.getRequestMethod();
            try {
                if (p.length < 2) {
                    send(exchange, 404, error("unknown route"));
                    return;
                }
                switch (p[1]) {
                    case "topics" -> topics(exchange, method, p);
                    case "groups" -> groups(exchange, method, p);
                    case "queues" -> queues(exchange, method, p);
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
            } catch (IllegalStateException conflict) {
                send(exchange, 409, error(conflict.getMessage()));
            } catch (IllegalArgumentException | ClassCastException badInput) {
                send(exchange, 400, error(badInput.getMessage()));
            }
        }
    }

    // ---------------------------------------------------------------- topics

    private void topics(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2 && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            RetentionPolicy policy = new RetentionPolicy(
                    (int) optionalLong(body, "segmentBytes", 1_048_576),
                    optionalLong(body, "retentionBytes", RetentionPolicy.UNLIMITED),
                    optionalLong(body, "retentionMs", RetentionPolicy.UNLIMITED));
            Topic t = broker.createTopic(requireString(body, "name"), (int) requireLong(body, "partitions"), policy);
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
            send(ex, 200, records.stream().map(MessageQueueHttpServer::recordJson).toList());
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
            int generation = (int) requireLong(body, "generation");
            switch (p[5]) {
                case "poll" -> {
                    List<Delivery> batch = g.poll(p[4], generation, (int) optionalLong(body, "max", 100));
                    send(ex, 200, batch.stream().map(d -> {
                        Map<String, Object> m = recordJson(d.record());
                        m.put("partition", d.partition().toString());
                        return m;
                    }).toList());
                }
                case "commit" -> send(ex, 200, offsetsJson(g.commit(p[4], generation)));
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
                    (int) optionalLong(body, "maxReceiveCount", 0));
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
                    int max = (int) optionalLong(body, "max", 1);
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
            return Json.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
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

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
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
