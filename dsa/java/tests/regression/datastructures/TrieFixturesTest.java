package regression.datastructures;

import datastructures.trie.Trie;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/trie.json} against {@link Trie}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class TrieFixturesTest {

    @TestFactory
    Stream<DynamicTest> trieScripts() {
        return DsFixtureScripts.scripts("trie", "cases", args -> {
            Trie t = new Trie();
            return Map.of(
                    "insert", op -> t.insert(op.get(1).asText()),
                    "search", op -> t.search(op.get(1).asText()),
                    "starts_with", op -> t.startsWith(op.get(1).asText()),
                    "count_prefix", op -> t.countPrefix(op.get(1).asText()),
                    "autocomplete", op -> t.autocomplete(op.get(1).asText()),
                    "delete", op -> t.delete(op.get(1).asText()),
                    "size", op -> t.size(),
                    "node_count", op -> t.nodeCount());
        });
    }
}
