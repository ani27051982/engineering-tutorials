package com.tutorials.indexing.planner;

/**
 * The planner's cost units, PostgreSQL's defaults: reading a page sequentially costs 1, a random
 * page 4 (a spinning disk's ratio; on SSDs people set 1.1 to 2, which makes indexes win more
 * often), and a little CPU per row and per predicate.
 *
 * @param seqPage        cost of a page read in physical order
 * @param randomPage     cost of a page read out of order
 * @param cpuTuple       cost of handling one heap row
 * @param cpuIndexTuple  cost of handling one index entry
 * @param cpuOperator    cost of evaluating one predicate
 * @author Animesh Kumar Dubey
 */
public record CostModel(double seqPage, double randomPage, double cpuTuple, double cpuIndexTuple, double cpuOperator) {

    /** @return PostgreSQL's defaults */
    public static CostModel postgres() {
        return new CostModel(1.0, 4.0, 0.01, 0.005, 0.0025);
    }

    /**
     * A copy with another random-page cost.
     *
     * @param cost the new random_page_cost
     * @return the copy
     */
    public CostModel withRandomPage(double cost) {
        return new CostModel(seqPage, cost, cpuTuple, cpuIndexTuple, cpuOperator);
    }
}
