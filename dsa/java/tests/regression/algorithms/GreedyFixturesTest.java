package regression.algorithms;

import algorithms.greedy.activityselection.ActivitySelection;
import algorithms.greedy.fractionalknapsack.FractionalKnapsack;
import algorithms.greedy.huffmancoding.HuffmanCoding;
import algorithms.greedy.huffmancoding.HuffmanCoding.SymbolFrequency;
import algorithms.greedy.jobsequencing.JobSequencing;
import algorithms.greedy.jobsequencing.JobSequencing.Job;
import algorithms.greedy.jobsequencing.JobSequencing.Schedule;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static regression.algorithms.MoreFixtureSupport.expect;
import static regression.algorithms.MoreFixtureSupport.isError;
import static regression.algorithms.MoreFixtureSupport.name;
import static regression.support.Fixtures.intArray;
import static regression.support.Fixtures.intMatrix;

/**
 * Replays {@code algorithms/greedy.json}: activity selection, fractional
 * knapsack, Huffman, job sequencing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GreedyFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/greedy.json");

    @TestFactory
    Stream<DynamicTest> activitySelection() {
        return Fixtures.each(DOC.get("activity_selection")).map(c -> DynamicTest.dynamicTest("activity_selection: " + name(c), () ->
                expect(c.get("expected"), () -> ActivitySelection.activitySelection(intMatrix(c.get("activities"))), "activity_selection")));
    }

    @TestFactory
    Stream<DynamicTest> fractionalKnapsack() {
        return Fixtures.each(DOC.get("fractional_knapsack")).map(c -> DynamicTest.dynamicTest("fractional_knapsack: " + name(c), () -> {
            int[] weights = intArray(c.get("weights"));
            int[] values = intArray(c.get("values"));
            long capacity = c.get("capacity").asLong();
            if (isError(c.get("expected"))) {
                assertThrows(IllegalArgumentException.class, () -> FractionalKnapsack.fractionalKnapsack(weights, values, capacity));
            } else {
                assertEquals(c.get("expected").asDouble(), FractionalKnapsack.fractionalKnapsack(weights, values, capacity), 1e-6);
            }
        }));
    }

    @TestFactory
    Stream<DynamicTest> huffman() {
        return Fixtures.each(DOC.get("huffman")).map(c -> DynamicTest.dynamicTest("huffman: " + name(c), () -> {
            List<SymbolFrequency> freqs = Fixtures.each(c.get("frequencies"))
                    .map(p -> new SymbolFrequency(p.get(0).asText(), p.get(1).asLong())).toList();
            expect(c.get("codes"), () -> HuffmanCoding.huffmanCodes(freqs).stream()
                    .map(sc -> List.of(sc.symbol(), sc.code())).toList(), "codes");
            expect(c.get("total_bits"), () -> HuffmanCoding.huffmanTotalBits(freqs), "total_bits");
        }));
    }

    @TestFactory
    Stream<DynamicTest> jobSequencing() {
        return Fixtures.each(DOC.get("job_sequencing")).map(c -> DynamicTest.dynamicTest("job_sequencing: " + name(c), () -> {
            List<Job> jobs = Fixtures.each(c.get("jobs"))
                    .map(j -> new Job(j.get(0).asText(), j.get(1).asInt(), j.get(2).asLong())).toList();
            expect(c.get("expected"), () -> {
                Schedule s = JobSequencing.jobSequencing(jobs);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("profit", s.profit());
                out.put("count", s.count());
                out.put("schedule", s.schedule());
                return out;
            }, "job_sequencing");
        }));
    }
}
