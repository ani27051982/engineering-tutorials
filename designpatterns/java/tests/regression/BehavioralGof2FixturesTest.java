package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import behavioral.chainofresponsibility.ApprovalResult;
import behavioral.chainofresponsibility.Approver;
import behavioral.iterator.PagedSongApi;
import behavioral.iterator.PaginatedIterator;
import behavioral.iterator.Playlist;
import behavioral.iterator.Song;
import behavioral.mediator.ChatRoom;
import behavioral.mediator.MembershipException;
import behavioral.mediator.User;
import behavioral.memento.Editor;
import behavioral.memento.History;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * chainofresponsibility.json, iterator.json, mediator.json and memento.json.
 *
 * <p>Each runner builds its results as Java values and converts them with Jackson's
 * {@code valueToTree}, so they compare to the fixture's {@code expected} node directly ({@code null},
 * numbers, strings, lists and maps all line up).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehavioralGof2FixturesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Stream<JsonNode> cases(String fixture) {
        return StreamSupport.stream(Fixtures.load(fixture).get("cases").spliterator(), false);
    }

    private static void assertMatches(JsonNode expected, Object actual) {
        assertEquals(expected, MAPPER.valueToTree(actual));
    }

    @Test
    void chainOrderAndLimitsMatchTheFixture() {
        JsonNode fixture = Fixtures.load("chainofresponsibility");
        List<String> order = new ArrayList<>();
        Map<String, Long> limits = new LinkedHashMap<>();
        for (Approver h = Approver.defaultChain(); h != null; h = h.nextHandler()) {
            order.add(h.name());
            limits.put(h.name(), h.limitCents());
        }
        assertEquals(Fixtures.strings(fixture.get("order")), order);
        // Compare as longs: Jackson reads 100000 as an IntNode but writes a Long as a LongNode,
        // and the two nodes are never equal even when the numbers are.
        Map<String, Long> expectedLimits = new LinkedHashMap<>();
        fixture.get("limits").fields().forEachRemaining(e -> expectedLimits.put(e.getKey(), e.getValue().asLong()));
        assertEquals(expectedLimits, limits);
    }

    @TestFactory
    Stream<DynamicTest> chainofresponsibility() {
        return cases("chainofresponsibility").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Object actual;
            try {
                ApprovalResult r = Approver.defaultChain().approve(c.get("inputs").get("amount_cents").asLong());
                actual = Map.of("approved_by", r.approvedBy(), "path", r.path());
            } catch (IllegalArgumentException e) {
                actual = Fixtures.ERROR;
            }
            assertMatches(c.get("expected"), actual);
        }));
    }

    @TestFactory
    Stream<DynamicTest> iterator() {
        return cases("iterator").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Playlist playlist = new Playlist();
            c.get("songs").forEach(s -> playlist.add(s.get("title").asText(), s.get("genre").asText()));
            JsonNode spec = c.get("iterator");
            PagedSongApi api = null;
            Iterator<Song> it;
            switch (spec.get("kind").asText()) {
                case "forward" -> it = playlist.iterator();
                case "reverse" -> it = playlist.reverseIterator();
                case "genre" -> it = playlist.genreIterator(spec.get("genre").asText());
                case "paged" -> {
                    api = new PagedSongApi(playlist.songs(), spec.get("page_size").asInt());
                    it = new PaginatedIterator(api);
                }
                default -> throw new IllegalArgumentException("unknown kind " + spec);
            }
            List<Object> actual = new ArrayList<>();
            for (JsonNode op : c.get("ops")) {
                switch (op.get(0).asText()) {
                    case "has_next" -> actual.add(it.hasNext());
                    case "next" -> {
                        try {
                            actual.add(it.next().title());
                        } catch (NoSuchElementException e) {
                            actual.add(Fixtures.ERROR);
                        }
                    }
                    case "drain" -> {
                        List<String> rest = new ArrayList<>();
                        it.forEachRemaining(s -> rest.add(s.title()));
                        actual.add(rest);
                    }
                    case "fetches" -> actual.add(api.fetchCount());
                    default -> throw new IllegalArgumentException("unknown op " + op);
                }
            }
            assertMatches(c.get("expected"), actual);
        }));
    }

    @TestFactory
    Stream<DynamicTest> mediator() {
        return cases("mediator").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            ChatRoom room = new ChatRoom();
            Map<String, User> users = new LinkedHashMap<>(); // one User per distinct name
            List<Object> results = new ArrayList<>();
            for (JsonNode op : c.get("ops")) {
                String kind = op.get(0).asText();
                User first = users.computeIfAbsent(op.get(1).asText(), n -> new User(n, room));
                if (kind.equals("send_to")) {
                    users.computeIfAbsent(op.get(2).asText(), n -> new User(n, room));
                }
                try {
                    switch (kind) {
                        case "join" -> {
                            room.join(first);
                            results.add(null);
                        }
                        case "leave" -> {
                            room.leave(first);
                            results.add(null);
                        }
                        case "send" -> results.add(first.send(op.get(2).asText()));
                        case "send_to" -> {
                            first.sendTo(op.get(2).asText(), op.get(3).asText());
                            results.add(null);
                        }
                        default -> throw new IllegalStateException("unknown op " + op);
                    }
                } catch (MembershipException | IllegalArgumentException e) {
                    results.add(Fixtures.ERROR);
                }
            }
            Map<String, List<String>> logs = new LinkedHashMap<>();
            users.forEach((name, u) -> logs.put(name, u.received()));
            Map<String, Object> actual = new LinkedHashMap<>();
            actual.put("results", results);
            actual.put("logs", logs);
            assertMatches(c.get("expected"), actual);
        }));
    }

    @TestFactory
    Stream<DynamicTest> memento() {
        return cases("memento").map(c -> DynamicTest.dynamicTest(c.get("name").asText(), () -> {
            Editor editor = new Editor();
            History<Editor.Snapshot> history = new History<>(c.get("max_history").asInt());
            List<Object> actual = new ArrayList<>();
            for (JsonNode op : c.get("ops")) {
                try {
                    switch (op.get(0).asText()) {
                        case "type" -> {
                            editor.type(op.get(1).asText());
                            actual.add(null);
                        }
                        case "move" -> {
                            editor.moveTo(op.get(1).asInt());
                            actual.add(null);
                        }
                        case "backspace" -> {
                            editor.backspace(op.get(1).asInt());
                            actual.add(null);
                        }
                        case "save" -> {
                            history.push(editor.save());
                            actual.add(history.size());
                        }
                        case "undo" -> {
                            editor.restore(history.pop());
                            actual.add(null);
                        }
                        case "text" -> actual.add(editor.text());
                        case "cursor" -> actual.add(editor.cursor());
                        case "history_size" -> actual.add(history.size());
                        default -> throw new UnsupportedOperationException("unknown op " + op);
                    }
                } catch (IllegalArgumentException | IllegalStateException e) {
                    actual.add(Fixtures.ERROR);
                }
            }
            assertMatches(c.get("expected"), actual);
        }));
    }
}
