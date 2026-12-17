package regression.datastructures;

import datastructures.stack.ArrayStack;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays the operation scripts in {@code datastructures/stack.json} against
 * {@link ArrayStack}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class StackFixturesTest {

    @TestFactory
    Stream<DynamicTest> arrayStackScripts() {
        return Fixtures.scriptTests("datastructures/stack.json", () -> {
            ArrayStack<Integer> s = new ArrayStack<>();
            return Map.of(
                    "push", op -> { s.push(op.get(1).asInt()); return null; },
                    "pop", op -> s.pop(),
                    "peek", op -> s.peek(),
                    "size", op -> s.size(),
                    "is_empty", op -> s.isEmpty());
        });
    }
}
