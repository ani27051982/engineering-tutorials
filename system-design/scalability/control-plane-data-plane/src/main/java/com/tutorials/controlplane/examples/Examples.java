package com.tutorials.controlplane.examples;

import com.tutorials.controlplane.sim.Capacity;
import com.tutorials.controlplane.support.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The worked examples. Each one returns plain maps and lists, runs the real code on a virtual
 * clock, and checks the claims that the README makes about it. The regression tests compare each
 * one with its golden file.
 *
 * @author Animesh Kumar Dubey
 */
public final class Examples {

    private Examples() {
    }

    /** @return every example by name, in the order of the README */
    public static Map<String, Supplier<Map<String, Object>>> all() {
        Map<String, Supplier<Map<String, Object>>> all = new LinkedHashMap<>();
        all.put("one_change", OneChange::run);
        all.put("control_plane_down", ControlPlaneDown::run);
        all.put("cold_start", ColdStarts::run);
        all.put("constant_work", ConstantWork::run);
        all.put("bad_files", BadFiles::run);
        all.put("wrong_but_valid", WrongButValid::run);
        all.put("what_waits", WhatWaits::run);
        all.put("capacity", Capacity::run);
        return all;
    }

    /**
     * Runs all examples and prints the tables of the README, or the JSON of the golden files.
     *
     * @param args {@code json} for one line of JSON per example
     */
    public static void main(String[] args) {
        // They have nothing in common, so they can run side by side.
        Map<String, Map<String, Object>> results = all().entrySet().parallelStream()
                .collect(Collectors.toConcurrentMap(Map.Entry::getKey, e -> e.getValue().get()));
        System.out.println(text(results, args.length > 0));
        System.out.println("OK: all claims of the examples hold");
    }

    /**
     * Results as text.
     *
     * @param results the results by name
     * @param json    true for one line of JSON per example, false for the tables of the README
     * @return the text
     */
    public static String text(Map<String, Map<String, Object>> results, boolean json) {
        return all().keySet().stream().map(name -> json
                ? Json.write(Json.map("example", name, "result", results.get(name)))
                : "== " + name + "\n\n" + String.join("\n", Tables.of(name, results.get(name))))
                .collect(Collectors.joining("\n"));
    }

    /** Work on a store or a disk in memory. */
    @FunctionalInterface
    public interface Work {
        /**
         * Does it.
         *
         * @throws IOException if the store or the disk does not work
         */
        void run() throws IOException;
    }

    /**
     * Prepares a scene on a store or a disk that works.
     *
     * @param work what to do
     */
    public static void sure(Work work) {
        try {
            work.run();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Something that the README says about an example.
     *
     * @param holds whether it is true in this run
     * @param what  the claim
     * @throws IllegalStateException if it is not
     */
    public static void claim(boolean holds, String what) {
        if (!holds) {
            throw new IllegalStateException("this example no longer shows what the README says: " + what);
        }
    }

    /**
     * A share in per cent with one digit.
     *
     * @param part the part
     * @param all  the whole
     * @return for example 12.5
     */
    public static double percent(double part, double all) {
        return Math.round(1000 * part / all) / 10.0;
    }
}
