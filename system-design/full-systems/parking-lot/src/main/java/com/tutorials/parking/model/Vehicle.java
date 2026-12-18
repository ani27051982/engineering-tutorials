package com.tutorials.parking.model;

/**
 * A vehicle at an entry gate, as the gate's plate reader and the driver's buttons see it.
 *
 * @param plate            licence plate (upper case, no spaces)
 * @param type             size class
 * @param electric         battery electric or plug-in hybrid
 * @param wantsCharging    the driver pressed "charge" at the gate (only meaningful if electric)
 * @param accessiblePermit the vehicle carries an accessibility permit
 * @author Animesh Kumar Dubey
 */
public record Vehicle(String plate, VehicleType type, boolean electric, boolean wantsCharging,
                      boolean accessiblePermit) {

    /** Validates and normalises. */
    public Vehicle {
        if (plate == null || !plate.matches("[A-Za-z0-9-]{1,16}")) {
            throw new IllegalArgumentException("plate must be 1 to 16 letters, digits or dashes");
        }
        plate = plate.toUpperCase(java.util.Locale.ROOT);
        if (type == null) {
            throw new IllegalArgumentException("vehicle type is required");
        }
        wantsCharging = wantsCharging && electric;
    }

    /**
     * A plain car.
     *
     * @param plate plate
     * @return the vehicle
     */
    public static Vehicle car(String plate) {
        return new Vehicle(plate, VehicleType.CAR, false, false, false);
    }

    /**
     * An electric car that wants to charge.
     *
     * @param plate plate
     * @return the vehicle
     */
    public static Vehicle ev(String plate) {
        return new Vehicle(plate, VehicleType.CAR, true, true, false);
    }

    /** @return a short description such as {@code car+ev} */
    public String describe() {
        return type.label() + (electric ? (wantsCharging ? "+ev(charge)" : "+ev") : "")
                + (accessiblePermit ? "+permit" : "");
    }
}
