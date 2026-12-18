package com.tutorials.indexing.table;

import java.util.List;

/**
 * The secondary indexes the examples and the simulation add to {@code orders}, in the order they
 * are added: the "3 indexes" configuration is the first three, "8 indexes" all of them.
 *
 * @author Animesh Kumar Dubey
 */
public final class StandardIndexes {

    private StandardIndexes() {
    }

    /** @return the eight index definitions */
    public static List<IndexDef> eight() {
        return List.of(
                IndexDef.on("orders_user_created", "userId", "createdAt").including("amount"),
                IndexDef.on("orders_status_created", "status", "createdAt"),
                IndexDef.on("orders_amount", "amount"),
                IndexDef.on("orders_created", "createdAt"),
                IndexDef.on("orders_country_created", "country", "createdAt"),
                IndexDef.on("orders_product", "productId"),
                IndexDef.on("orders_seller_status", "sellerId", "status"),
                IndexDef.on("orders_coupon", "coupon"));
    }

    /**
     * The first {@code n} of them.
     *
     * @param n 0 to 8
     * @return the definitions
     */
    public static List<IndexDef> first(int n) {
        return eight().subList(0, n);
    }
}
