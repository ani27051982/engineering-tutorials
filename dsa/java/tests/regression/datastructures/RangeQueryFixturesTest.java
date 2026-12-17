package regression.datastructures;

import datastructures.rangequery.FenwickTree;
import datastructures.rangequery.SegmentTree;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/rangequery.json}: {@code segmenttree} against
 * {@link SegmentTree} and {@code fenwicktree} against {@link FenwickTree}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class RangeQueryFixturesTest {

    @TestFactory
    Stream<DynamicTest> segmentTreeScripts() {
        return DsFixtureScripts.scripts("rangequery", "segmenttree", args -> {
            SegmentTree t = new SegmentTree(Fixtures.intArray(args.get(0)));
            return Map.of(
                    "range_sum", op -> t.rangeSum(op.get(1).asInt(), op.get(2).asInt()),
                    "range_min", op -> t.rangeMin(op.get(1).asInt(), op.get(2).asInt()),
                    "update", op -> { t.update(op.get(1).asInt(), op.get(2).asInt()); return null; },
                    "get", op -> t.get(op.get(1).asInt()),
                    "size", op -> t.size(),
                    "to_list", op -> t.toList());
        });
    }

    @TestFactory
    Stream<DynamicTest> fenwickTreeScripts() {
        return DsFixtureScripts.scripts("rangequery", "fenwicktree", args -> {
            FenwickTree t = new FenwickTree(Fixtures.intArray(args.get(0)));
            return Map.of(
                    "prefix_sum", op -> t.prefixSum(op.get(1).asInt()),
                    "range_sum", op -> t.rangeSum(op.get(1).asInt(), op.get(2).asInt()),
                    "add", op -> { t.add(op.get(1).asInt(), op.get(2).asInt()); return null; },
                    "update", op -> { t.update(op.get(1).asInt(), op.get(2).asInt()); return null; },
                    "get", op -> t.get(op.get(1).asInt()),
                    "size", op -> t.size(),
                    "to_list", op -> t.toList());
        });
    }
}
