package com.tutorials.architectures.modules.payments;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.payments.internal.PaymentsModule;

/**
 * Factory of the payments module (no dependencies on other modules; it calls the external
 * provider).
 *
 * @author Animesh Kumar Dubey
 */
public final class Payments {

    /** Module name, also its schema name. */
    public static final String MODULE = "payments";

    private Payments() {
    }

    /**
     * Creates the module.
     *
     * @param schema   a schema handle claimed for {@link #MODULE}
     * @param provider the payment provider
     * @return the API
     */
    public static PaymentsApi create(Schema schema, PaymentProvider provider) {
        return new PaymentsModule(schema, provider);
    }
}
