package regression.datastructures;

import com.fasterxml.jackson.databind.JsonNode;
import datastructures.hashtable.ChainingHashTable;
import datastructures.hashtable.Entry;
import datastructures.hashtable.LinearProbingHashTable;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/hashtable.json}: key {@code chaining} against
 * {@link ChainingHashTable}, key {@code linearprobing} against {@link LinearProbingHashTable}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class HashTableFixturesTest {

    @TestFactory
    Stream<DynamicTest> chainingScripts() {
        return DsFixtureScripts.scripts("hashtable", "chaining", args -> {
            ChainingHashTable<Integer, Integer> t = new ChainingHashTable<>();
            return ops(t::put, t::get, t::contains, t::remove, t::size, t::isEmpty, t::capacity, t::keys, t::items);
        });
    }

    @TestFactory
    Stream<DynamicTest> linearProbingScripts() {
        return DsFixtureScripts.scripts("hashtable", "linearprobing", args -> {
            LinearProbingHashTable<Integer, Integer> t = new LinearProbingHashTable<>();
            return ops(t::put, t::get, t::contains, t::remove, t::size, t::isEmpty, t::capacity, t::keys, t::items);
        });
    }

    /** The two tables share no interface (each lesson stands alone), so bind method refs. */
    private static Map<String, Function<JsonNode, Object>> ops(
            java.util.function.BiFunction<Integer, Integer, Boolean> put,
            Function<Integer, Integer> get,
            Function<Integer, Boolean> contains,
            Function<Integer, Boolean> remove,
            java.util.function.IntSupplier size,
            java.util.function.BooleanSupplier isEmpty,
            java.util.function.IntSupplier capacity,
            java.util.function.Supplier<List<Integer>> keys,
            java.util.function.Supplier<List<Entry<Integer, Integer>>> items) {
        return Map.of(
                "put", op -> put.apply(op.get(1).asInt(), op.get(2).asInt()),
                "get", op -> get.apply(op.get(1).asInt()),
                "contains", op -> contains.apply(op.get(1).asInt()),
                "remove", op -> remove.apply(op.get(1).asInt()),
                "size", op -> size.getAsInt(),
                "is_empty", op -> isEmpty.getAsBoolean(),
                "capacity", op -> capacity.getAsInt(),
                "keys", op -> keys.get(),
                "items", op -> items.get().stream().map(e -> List.of(e.key(), e.value())).toList());
    }
}
