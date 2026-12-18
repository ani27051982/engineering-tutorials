// Author: Animesh Kumar Dubey
package com.tutorials.tickets.catalog;

import java.util.Arrays;

/**
 * One row of a seat map: a label, a category, a price and the sizes of its blocks (seats
 * between aisles). {@code new RowDef("A", Category.SILVER, 20_000, 4, 10, 4)} is a row of
 * 18 seats with two aisles.
 *
 * @param label      row label, for example {@code A}
 * @param category   category of every seat in the row
 * @param priceMinor price of every seat in the row, in minor units
 * @param blocks     seats per block, left to right
 * @author Animesh Kumar Dubey
 */
public record RowDef(String label, Category category, long priceMinor, int... blocks) {

    /** Validates and copies the block sizes. */
    public RowDef {
        if (blocks.length == 0 || Arrays.stream(blocks).anyMatch(b -> b < 1)) {
            throw new IllegalArgumentException("a row needs blocks of at least one seat");
        }
        blocks = blocks.clone();
    }

    /** @return the block sizes (a copy) */
    @Override
    public int[] blocks() {
        return blocks.clone();
    }

    /** @return seats in the row */
    public int seats() {
        return Arrays.stream(blocks).sum();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof RowDef r && r.label.equals(label) && r.category == category
                && r.priceMinor == priceMinor && Arrays.equals(r.blocks, blocks);
    }

    @Override
    public int hashCode() {
        return label.hashCode() * 31 + Arrays.hashCode(blocks);
    }

    @Override
    public String toString() {
        return "RowDef[" + label + ", " + category + ", " + priceMinor + ", " + Arrays.toString(blocks) + "]";
    }
}
