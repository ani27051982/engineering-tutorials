// Author: Animesh Kumar Dubey
package com.tutorials.tickets.catalog;

/**
 * One physical seat of a screen's seat map.
 *
 * @param id         row label and number, for example {@code C7}
 * @param index      position in the screen's seat array (0 based), used as the array index
 *                   of every per-show inventory structure
 * @param row        row index (0 is the row nearest the screen or stage)
 * @param block      which block of the row the seat is in; blocks are separated by aisles,
 *                   so two seats are adjacent only inside one block
 * @param posInBlock position inside the block (0 based)
 * @param blockSize  seats in the block
 * @param category   price category of the row
 * @param priceMinor price in minor units (paise)
 * @author Animesh Kumar Dubey
 */
public record SeatDef(String id, int index, int row, int block, int posInBlock, int blockSize, Category category,
                      long priceMinor) {
}
