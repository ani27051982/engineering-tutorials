package structural.facade;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Subsystem 3 of the facade lesson: creates shipments with tracking numbers
 * {@code TRK-1}, ...
 *
 * @author Animesh Kumar Dubey
 */
public final class ShippingService {

    private final Map<String, String> shipments = new LinkedHashMap<>();
    private int nextId = 1;

    /** Creates a shipping service with no shipments. */
    public ShippingService() {
        // nothing shipped
    }

    /**
     * Books a shipment.
     *
     * @param orderId order being shipped
     * @param address delivery address, not blank
     * @return tracking number
     * @throws IllegalArgumentException if the address is blank
     */
    public String ship(String orderId, String address) {
        if (address == null || address.isBlank()) {
            throw new IllegalArgumentException("shipping address must not be blank");
        }
        String tracking = "TRK-" + nextId++;
        shipments.put(tracking, orderId);
        return tracking;
    }

    /**
     * Number of booked shipments.
     *
     * @return shipment count
     */
    public int shipmentCount() {
        return shipments.size();
    }
}
