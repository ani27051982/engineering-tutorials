package com.tutorials.architectures.modules.inventory;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.inventory.internal.InventoryModule;

/**
 * Factory of the inventory module (no dependencies on other modules).
 *
 * @author Animesh Kumar Dubey
 */
public final class Inventory {

    /** Module name, also its schema name. */
    public static final String MODULE = "inventory";

    private Inventory() {
    }

    /**
     * Creates the module.
     *
     * @param schema a schema handle claimed for {@link #MODULE}
     * @return the API
     */
    public static InventoryApi create(Schema schema) {
        return new InventoryModule(schema);
    }
}
