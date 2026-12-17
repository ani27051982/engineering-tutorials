package regression.datastructures;

import datastructures.disjointset.DisjointSet;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/disjointset.json} against {@link DisjointSet}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DisjointSetFixturesTest {

    @TestFactory
    Stream<DynamicTest> disjointSetScripts() {
        return DsFixtureScripts.scripts("disjointset", "cases", args -> {
            DisjointSet s = new DisjointSet(args.get(0).asInt());
            return Map.of(
                    "find", op -> s.find(op.get(1).asInt()),
                    "union", op -> s.union(op.get(1).asInt(), op.get(2).asInt()),
                    "connected", op -> s.connected(op.get(1).asInt(), op.get(2).asInt()),
                    "count", op -> s.count(),
                    "size_of", op -> s.sizeOf(op.get(1).asInt()),
                    "groups", op -> s.groups());
        });
    }
}
