package com.tutorials.indexing.examples;

import com.tutorials.indexing.http.Json;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The five worked examples. Each returns plain maps and lists, so the same output is printed by
 * {@code make examples} / {@code make run-all} and compared with
 * {@code tests/regression/golden/<name>.json} by the regression tests. Everything is counted in
 * pages on a simulated disk, with fixed seeds: same output on every machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class Examples {

    private Examples() {
    }

    /** @return example name to its scenario, in README order */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> m = new LinkedHashMap<>();
        m.put("btree_vs_lsm", StorageExamples::btreeVsLsm);
        m.put("composite_and_covering", IndexExamples::compositeAndCovering);
        m.put("write_cost_and_builds", IndexExamples::writeCostAndBuilds);
        m.put("secondary_indexes_sharded", ShardExamples::secondaryIndexesSharded);
        m.put("hot_pages", HotPagesExperiment::hotPages);
        return m;
    }

    /**
     * Prints every example as JSON.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        for (Map.Entry<String, Supplier<Object>> e : all().entrySet()) {
            System.out.println("== " + e.getKey());
            System.out.println(Json.write(e.getValue().get()));
        }
    }
}
