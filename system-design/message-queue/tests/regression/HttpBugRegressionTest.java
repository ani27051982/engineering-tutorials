package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.messagequeue.Broker;
import com.tutorials.messagequeue.http.MessageQueueHttpServer;
import com.tutorials.messagequeue.support.ManualClock;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions of the HTTP layer: what a retry, a restart or an odd request must
 * never do.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class HttpBugRegressionTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** A manual clock that fails one read on request: a stand-in for any unforeseen bug in a handler. */
    private static final class FailingOnceClock extends Clock {
        private final ManualClock inner = new ManualClock(Instant.parse("2026-03-01T00:00:00Z"));
        private final AtomicBoolean failNext = new AtomicBoolean();

        @Override
        public ZoneId getZone() {
            return inner.getZone();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            if (failNext.getAndSet(false)) {
                throw new UnsupportedOperationException("clock failed");
            }
            return inner.instant();
        }
    }

    private final HttpClient client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final FailingOnceClock clock = new FailingOnceClock();
    private final List<String> logLines = new CopyOnWriteArrayList<>();
    private MessageQueueHttpServer server;

    private record Reply(int status, JsonNode body) {
    }

    @BeforeEach
    void start() throws Exception {
        server = new MessageQueueHttpServer(0, new Broker(clock), logLines::add);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private Reply send(String method, String path, String body) throws Exception {
        return send(method, path, body, Duration.ofSeconds(15));
    }

    private Reply send(String method, String path, String body, Duration timeout) throws Exception {
        HttpResponse<String> r = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path)).timeout(timeout)
                        .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                                : HttpRequest.BodyPublishers.ofString(body))
                        .build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(r.statusCode(), JSON.readTree(r.body()));
    }

    private static List<String> values(Reply r) {
        List<String> out = new ArrayList<>();
        r.body().forEach(n -> out.add(n.get("value").asText()));
        return out;
    }

    private void fiveRecordsAndAGroup() throws Exception {
        send("POST", "/topics", "{\"name\":\"t\",\"partitions\":1}");
        for (int i = 0; i < 5; i++) {
            send("POST", "/topics/t/records", "{\"value\":\"v" + i + "\"}");
        }
        send("POST", "/groups", "{\"groupId\":\"g\",\"topics\":[\"t\"]}");
        send("POST", "/groups/g/members", "{\"memberId\":\"c1\"}");
    }

    /**
     * Bug: the answer to a poll got lost, the client polled again, and nothing it could
     * send brought the first batch back: its next commit covered records it never saw.
     */
    @Test
    void bugALostPollAnswerCouldNotBeReadAgain() throws Exception {
        fiveRecordsAndAGroup();
        send("POST", "/groups/g/members/c1/poll", "{\"generation\":1,\"max\":2}"); // the answer never arrives
        assertEquals(1, send("POST", "/groups/g/members", "{\"memberId\":\"c1\"}").body().get("generation").asInt());
        Reply again = send("POST", "/groups/g/members/c1/poll", "{\"generation\":1,\"max\":2}");
        assertEquals(List.of("v0", "v1"), values(again), "joining again restarts at the committed offset");
    }

    /** Bug: a commit that named its offsets had them ignored and the server's position committed instead. */
    @Test
    void bugOffsetsSentWithACommitWereIgnored() throws Exception {
        fiveRecordsAndAGroup();
        send("POST", "/groups/g/members/c1/poll", "{\"generation\":1,\"max\":4}");
        Reply done = send("POST", "/groups/g/members/c1/commit", "{\"generation\":1,\"offsets\":{\"t-0\":2}}");
        assertEquals("{\"t-0\":2}", done.body().toString());
        assertEquals(2, send("GET", "/groups/g", null).body().get("committed").get("t-0").asInt());
        for (String bad : List.of("[]", "{\"t-0\":\"2\"}", "{\"t-0\":6}", "{\"t-1\":0}", "{\"t\":0}", "{\"-0\":0}",
                "{\"t-x\":0}", "{\"other-0\":0}")) {
            assertEquals(400, send("POST", "/groups/g/members/c1/commit",
                    "{\"generation\":1,\"offsets\":" + bad + "}").status(), bad);
        }
        assertEquals(2, send("GET", "/groups/g", null).body().get("committed").get("t-0").asInt(), "nothing moved");
    }

    /**
     * Bug: an idempotent record without a key went round robin again on its retry, so the
     * same sequence number was stored a second time on another partition.
     */
    @Test
    void bugIdempotentRetryWithoutAKeyWentToAnotherPartition() throws Exception {
        send("POST", "/cluster/topics", "{\"name\":\"ledger\",\"partitions\":3}");
        long pid = send("POST", "/cluster/producers", null).body().get("producerId").asLong();
        String record = "\"value\":\"debit 10\",\"producerId\":" + pid + ",\"sequence\":0}";
        assertEquals(400, send("POST", "/cluster/topics/ledger/records", "{" + record).status(),
                "a retry could not find its partition again");
        for (String where : List.of("{\"partition\":2,", "{\"key\":\"acct-7\",")) {
            Reply first = send("POST", "/cluster/topics/ledger/records", where + record);
            Reply retry = send("POST", "/cluster/topics/ledger/records", where + record);
            assertEquals(201, first.status());
            assertFalse(first.body().get("duplicate").asBoolean());
            assertTrue(retry.body().get("duplicate").asBoolean());
            assertEquals(first.body().get("partition"), retry.body().get("partition"));
        }
        assertEquals(400, send("POST", "/cluster/topics/ledger/records", "{\"partition\":3," + record).status());
    }

    /**
     * Bug: a producer id the server had never handed out was accepted. The producer that
     * was given that id later had its first records answered as duplicates and dropped.
     */
    @Test
    void bugAnInventedProducerIdSwallowedTheRecordsOfTheRealOne() throws Exception {
        send("POST", "/cluster/topics", "{\"name\":\"ledger\",\"partitions\":1}");
        for (int invented : new int[] {1, 0, -7}) {
            assertEquals(400, send("POST", "/cluster/topics/ledger/records",
                    "{\"value\":\"invented\",\"producerId\":" + invented + ",\"sequence\":0}").status());
        }
        long pid = send("POST", "/cluster/producers", null).body().get("producerId").asLong();
        Reply real = send("POST", "/cluster/topics/ledger/records",
                "{\"value\":\"real\",\"producerId\":" + pid + ",\"sequence\":0}");
        assertFalse(real.body().get("duplicate").asBoolean());
        assertEquals(List.of("real"), values(send("GET", "/cluster/topics/ledger/partitions/0/records", null)));
    }

    /**
     * Bug: trailing slashes were cut with a regular expression that takes quadratic time
     * on a run of slashes in the middle: one 60 KB path kept a request thread busy for
     * more than a minute.
     */
    @Test
    void bugAPathFullOfSlashesKeptAThreadBusy() throws Exception {
        assertEquals(404, send("GET", "/a" + "/".repeat(60_000) + "x", null).status());
        assertEquals(200, send("GET", "/topics///", null).status(), "trailing slashes are still cut");
    }

    /** Bug: a request body of any size was read into memory and kept. */
    @Test
    void bugABodyOfAnySizeWasAccepted() throws Exception {
        send("POST", "/topics", "{\"name\":\"t\",\"partitions\":1}");
        String frame = "{\"value\":\"\"}";
        int room = MessageQueueHttpServer.MAX_BODY_BYTES - frame.length();
        assertEquals(201, send("POST", "/topics/t/records", "{\"value\":\"" + "x".repeat(room) + "\"}").status());
        assertEquals(413, send("POST", "/topics/t/records", "{\"value\":\"" + "x".repeat(room + 1) + "\"}").status());
        assertEquals(1, send("GET", "/topics/t", null).body().get("partitions").get(0).get("logEndOffset").asInt());
    }

    /**
     * Bug: clients that announced a body and never sent it held all eight request threads
     * for as long as they liked, and no other request was answered.
     */
    @Test
    void bugBodiesThatNeverArriveStoppedTheServer() throws Exception {
        List<Socket> stalled = new ArrayList<>();
        try {
            for (int i = 0; i < 8; i++) {
                Socket s = new Socket("127.0.0.1", server.port());
                stalled.add(s);
                s.getOutputStream().write(("POST /topics HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\n{")
                        .getBytes(StandardCharsets.US_ASCII));
            }
            assertEquals(200, send("GET", "/topics", null, Duration.ofSeconds(60)).status(),
                    "the server must give up on them after its 10 s limit");
        } finally {
            for (Socket s : stalled) {
                s.close();
            }
        }
    }

    /** Bug: an exception nobody mapped closed the connection without any answer. */
    @Test
    void bugAnUnexpectedExceptionGotNoAnswer() throws Exception {
        send("POST", "/topics", "{\"name\":\"t\",\"partitions\":1}");
        clock.failNext.set(true);
        Reply failed = send("POST", "/topics/t/records", "{\"value\":\"v\"}");
        assertEquals(500, failed.status());
        assertEquals("internal error", failed.body().get("error").asText(), "no internals in the answer");
        JsonNode line = JSON.readTree(logLines.getLast());
        assertEquals(500, line.get("status").asInt());
        assertEquals("ERROR", line.get("level").asText());
        assertTrue(line.get("exception").asText().contains("clock failed"), "the log says what happened");
        assertEquals(201, send("POST", "/topics/t/records", "{\"value\":\"v\"}").status(), "and the server goes on");
    }

    /**
     * Bug: numbers were cut to 32 or 16 bits, so generation 4294967297 passed the fence as
     * generation 1 and 4294967298 partitions made 2.
     */
    @Test
    void bugNumbersOutOfRangeWereCutInsteadOfRefused() throws Exception {
        assertEquals(400, send("POST", "/topics", "{\"name\":\"cut\",\"partitions\":4294967298}").status());
        fiveRecordsAndAGroup();
        assertEquals(400, send("POST", "/groups/g/members/c1/poll", "{\"generation\":4294967297}").status());
        assertEquals(400, send("POST", "/groups/g/members/c1/poll", "{\"generation\":1,\"max\":4294967297}").status());
        send("POST", "/cluster/topics", "{\"name\":\"c\",\"partitions\":1}");
        long pid = send("POST", "/cluster/producers", null).body().get("producerId").asLong();
        String record = "{\"value\":\"v\",\"producerId\":" + pid + ",\"sequence\":0,\"producerEpoch\":";
        assertEquals(400, send("POST", "/cluster/topics/c/records", record + "65537}").status());
        assertEquals(400, send("POST", "/cluster/topics/c/records", record + "-1}").status());
        assertEquals(201, send("POST", "/cluster/topics/c/records", record + "1}").status());
    }

    /** Bug: groups and members got names that no route could reach, and a doubled topic a doubled metric. */
    @Test
    void bugGroupsWereCreatedThatCouldNotBeUsed() throws Exception {
        send("POST", "/topics", "{\"name\":\"t\",\"partitions\":1}");
        assertEquals(400, send("POST", "/groups", "{\"groupId\":\"a/b\",\"topics\":[\"t\"]}").status());
        assertEquals(400, send("POST", "/groups",
                "{\"groupId\":\"g\",\"topics\":[\"t\"],\"sessionTimeoutMs\":0}").status());
        assertEquals(201, send("POST", "/groups", "{\"groupId\":\"g\",\"topics\":[\"t\",\"t\"]}").status());
        assertEquals(400, send("POST", "/groups/g/members", "{\"memberId\":\"a/b\"}").status());
        long lagLines = server.metrics().scrape().lines()
                .filter(l -> l.startsWith("mq_consumer_lag{group=\"g\",partition=\"t-0\"}")).count();
        assertEquals(1, lagLines, "Prometheus refuses a scrape with the same series twice");
    }

    /**
     * Bug: "restart" of a broker that was up, with {@code diskLost}, emptied the log of the
     * working leader and left it leading.
     */
    @Test
    void bugRestartOfARunningBrokerWipedTheLeader() throws Exception {
        send("POST", "/cluster/topics", "{\"name\":\"c\",\"partitions\":1}");
        send("POST", "/cluster/topics/c/records", "{\"value\":\"a\"}");
        assertEquals(409, send("POST", "/cluster/brokers/0/restart", "{\"diskLost\":true}").status());
        assertEquals(List.of("a"), values(send("GET", "/cluster/topics/c/partitions/0/records", null)));
        assertNotEquals(500, send("POST", "/cluster/brokers/3/restart", "{}").status());
    }
}
