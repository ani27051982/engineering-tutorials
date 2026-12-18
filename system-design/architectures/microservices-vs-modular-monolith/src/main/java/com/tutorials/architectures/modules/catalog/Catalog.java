package com.tutorials.architectures.modules.catalog;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.catalog.internal.CatalogModule;

/**
 * Factory of the catalog module. Composition roots (the monolith, the catalog service) call
 * this; nothing outside the module touches {@code catalog.internal}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Catalog {

    /** Module name, also its schema name. */
    public static final String MODULE = "catalog";

    private Catalog() {
    }

    /**
     * Creates the module on its own schema.
     *
     * @param schema a schema handle claimed for {@link #MODULE}
     * @return the API
     */
    public static CatalogApi create(Schema schema) {
        return new CatalogModule(schema);
    }
}
