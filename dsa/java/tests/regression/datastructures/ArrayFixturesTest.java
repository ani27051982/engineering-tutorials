package regression.datastructures;

import datastructures.array.DynamicArray;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays the operation scripts in {@code datastructures/array.json} against
 * {@link DynamicArray}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class ArrayFixturesTest {

    @TestFactory
    Stream<DynamicTest> dynamicArrayScripts() {
        return Fixtures.scriptTests("datastructures/array.json", () -> {
            DynamicArray<Integer> a = new DynamicArray<>();
            return Map.of(
                    "push", op -> { a.push(op.get(1).asInt()); return null; },
                    "get", op -> a.get(op.get(1).asInt()),
                    "set", op -> { a.set(op.get(1).asInt(), op.get(2).asInt()); return null; },
                    "insert", op -> { a.insert(op.get(1).asInt(), op.get(2).asInt()); return null; },
                    "remove", op -> a.remove(op.get(1).asInt()),
                    "index_of", op -> a.indexOf(op.get(1).asInt()),
                    "size", op -> a.size(),
                    "capacity", op -> a.capacity(),
                    "to_list", op -> a.toList());
        });
    }
}
