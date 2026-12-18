package com.tutorials.parking.core;

import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.model.VehicleType;
import java.util.ArrayList;
import java.util.List;

/**
 * Which vehicle may use which spot, and in which order the types are tried.
 *
 * <ul>
 *   <li>A motorcycle fits a motorcycle, compact or large bay; a car a compact or large bay; a
 *       van only a large bay.</li>
 *   <li>EV bays are for electric cars only (a charger bay taken by a petrol car is a charger
 *       nobody can use).</li>
 *   <li>Accessible bays are for vehicles with a permit only (cars and vans).</li>
 * </ul>
 * The default preference is "accessible first if you have a permit, then the smallest bay
 * that fits, EV bays last": small vehicles must not use up the large bays, and an electric car
 * that does not want to charge only takes a charger bay as overflow. The EV-first strategy
 * changes that order for drivers who want to charge.
 *
 * @author Animesh Kumar Dubey
 */
public final class FitRules {

    private FitRules() {
    }

    /**
     * @param v vehicle
     * @param t spot type
     * @return whether the vehicle may park in that type of bay
     */
    public static boolean fits(Vehicle v, SpotType t) {
        return switch (t) {
            case MOTORCYCLE -> v.type() == VehicleType.MOTORCYCLE;
            case COMPACT -> v.type() != VehicleType.VAN;
            case LARGE -> true;
            case EV -> v.electric() && v.type() == VehicleType.CAR;
            case ACCESSIBLE -> v.accessiblePermit() && v.type() != VehicleType.MOTORCYCLE;
        };
    }

    /**
     * @param v vehicle
     * @return the types it may use, in default preference order
     */
    public static List<SpotType> preference(Vehicle v) {
        List<SpotType> out = new ArrayList<>();
        for (SpotType t : new SpotType[] {SpotType.ACCESSIBLE, SpotType.MOTORCYCLE, SpotType.COMPACT, SpotType.LARGE,
            SpotType.EV}) {
            if (fits(v, t)) {
                out.add(t);
            }
        }
        return out;
    }
}
