// Author: Animesh Kumar Dubey
package com.tutorials.tickets.catalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A screen (or a hall, or an arena) of a venue and its fixed seat map. Shows are scheduled
 * on a screen; every show of the screen has its own inventory but shares this layout, so
 * the layout is stored once (table {@code seat_layout}) and a show only stores status per
 * seat index. Seat ids are the row label and the number ({@code C7}); when the label ends
 * in a digit a dash separates them ({@code S012-R03-17}).
 *
 * @author Animesh Kumar Dubey
 */
public final class Screen {

    private final String id;
    private final String venueId;
    private final String name;
    private final List<RowDef> rows;
    private final List<SeatDef> seats;
    private final Map<String, SeatDef> byId = new HashMap<>();
    private final int[][] blockStart;

    /**
     * @param id      screen id, for example {@code scr-mum-1-audi1}
     * @param venueId venue it belongs to
     * @param name    display name
     * @param rows    rows, nearest the screen first
     */
    public Screen(String id, String venueId, String name, List<RowDef> rows) {
        this.id = id;
        this.venueId = venueId;
        this.name = name;
        this.rows = List.copyOf(rows);
        List<SeatDef> all = new ArrayList<>();
        blockStart = new int[rows.size()][];
        for (int r = 0; r < rows.size(); r++) {
            RowDef row = rows.get(r);
            int[] blocks = row.blocks();
            blockStart[r] = new int[blocks.length];
            int number = 1;
            for (int b = 0; b < blocks.length; b++) {
                blockStart[r][b] = all.size();
                for (int p = 0; p < blocks[b]; p++) {
                    String seatId = Character.isDigit(row.label().charAt(row.label().length() - 1))
                            ? row.label() + "-" + number : row.label() + number;
                    SeatDef s = new SeatDef(seatId, all.size(), r, b, p, blocks[b], row.category(),
                            row.priceMinor());
                    all.add(s);
                    if (byId.put(s.id(), s) != null) {
                        throw new IllegalArgumentException("duplicate seat " + s.id());
                    }
                    number++;
                }
            }
        }
        this.seats = Collections.unmodifiableList(all);
    }

    /** @return the screen id */
    public String id() {
        return id;
    }

    /** @return the venue id */
    public String venueId() {
        return venueId;
    }

    /** @return the display name */
    public String name() {
        return name;
    }

    /** @return the rows */
    public List<RowDef> rows() {
        return rows;
    }

    /** @return every seat in index order */
    public List<SeatDef> seats() {
        return seats;
    }

    /** @return number of seats */
    public int capacity() {
        return seats.size();
    }

    /**
     * @param seatId for example {@code C7}
     * @return the seat, or null if the screen has no such seat
     */
    public SeatDef seat(String seatId) {
        return byId.get(seatId);
    }

    /**
     * @param row   row index
     * @param block block index
     * @return index of the first seat of that block
     */
    public int blockStart(int row, int block) {
        return blockStart[row][block];
    }

    /**
     * @param row row index
     * @return number of blocks in the row
     */
    public int blocks(int row) {
        return blockStart[row].length;
    }
}
