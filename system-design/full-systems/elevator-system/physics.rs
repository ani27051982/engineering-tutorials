//! Car physics: motion profiles, travel times and energy.
//!
//! A car is driven along a trapezoidal speed profile: it accelerates at a
//! constant rate up to the rated speed, cruises, and decelerates at the same
//! rate so that it stops exactly at the floor it aims for. Short trips never
//! reach the rated speed (a triangular profile). Jerk (the rate of change of
//! acceleration, limited in real drives for comfort) is ignored, which makes
//! every trip about half a second shorter than a real one.
//!
//! The simulation integrates the motion in fixed steps of virtual time
//! ([`step_toward`]); the dispatchers and the capacity formulas use the
//! closed form ([`travel_time`]). Both use only `+ - * /` and `sqrt`, which
//! IEEE 754 specifies exactly, so every number is the same on every machine.
//!
//! **Energy.** The car is hung on ropes over a traction sheave with a
//! counterweight on the other side, usually the car's own mass plus 40 to
//! 50% of the rated load. The motor only lifts the difference: an empty car
//! going up is pulled up by the heavier counterweight, and the drive can
//! feed that energy back (regenerative braking), as it can the kinetic
//! energy of every deceleration. [`mechanical_power_w`] gives the power at
//! the sheave; [`energy_split`] turns it into what the drive draws and what
//! a regenerative drive returns.
//!
//! Author: Animesh Kumar Dubey

/// Gravity, m/s².
pub const G: f64 = 9.81;

/// Everything about one car model.
#[derive(Debug, Clone, PartialEq)]
pub struct CarSpec {
    /// Rated (cruise) speed, m/s.
    pub rated_speed_mps: f64,
    /// Acceleration and deceleration, m/s².
    pub accel_mps2: f64,
    /// Emergency stop deceleration, m/s².
    pub emergency_decel_mps2: f64,
    /// Rated load in people.
    pub capacity_people: u32,
    /// Rated load, kg.
    pub capacity_kg: f64,
    /// Mass of the empty car, kg.
    pub car_mass_kg: f64,
    /// Counterweight mass, kg (car mass plus a share of the rated load).
    pub counterweight_kg: f64,
    /// Time for the doors to open fully, s.
    pub door_open_s: f64,
    /// Time for the doors to close fully, s.
    pub door_close_s: f64,
    /// Shortest time the doors stay fully open at a stop, s.
    pub min_dwell_s: f64,
    /// Time for one person to get in or out, s.
    pub transfer_s: f64,
    /// How many times the doors reopen for a late passenger before they
    /// close regardless (nudging).
    pub max_reopens: u32,
    /// Share of electrical power that reaches the sheave when motoring.
    pub drive_efficiency: f64,
    /// Share of mechanical power a regenerative drive returns to the grid.
    pub regen_efficiency: f64,
    /// Rail and rope friction, N (always opposes motion).
    pub friction_n: f64,
    /// Standby power of a car in service (lights, fan, controls), W.
    pub standby_w: f64,
    /// Standby power once the car has slept, W.
    pub sleep_w: f64,
    /// Idle time before the car dims its lights and fan, s.
    pub sleep_after_s: f64,
    /// Speed for rescue and levelling moves, m/s.
    pub inspection_speed_mps: f64,
}

impl Default for CarSpec {
    /// A high-rise passenger car: 1,600 kg / 21 persons, 5 m/s, 1 m/s²,
    /// centre-opening doors (1.8 s open, 2.6 s close).
    fn default() -> Self {
        CarSpec {
            rated_speed_mps: 5.0,
            accel_mps2: 1.0,
            emergency_decel_mps2: 1.5,
            capacity_people: 21,
            capacity_kg: 1600.0,
            car_mass_kg: 1500.0,
            counterweight_kg: 1500.0 + 0.45 * 1600.0,
            door_open_s: 1.8,
            door_close_s: 2.6,
            min_dwell_s: 2.0,
            transfer_s: 1.0,
            max_reopens: 2,
            drive_efficiency: 0.80,
            regen_efficiency: 0.65,
            friction_n: 800.0,
            standby_w: 250.0,
            sleep_w: 60.0,
            sleep_after_s: 300.0,
            inspection_speed_mps: 0.3,
        }
    }
}

/// Distance needed to stop from speed `v` at deceleration `a`.
pub fn stopping_distance(v: f64, a: f64) -> f64 {
    v * v / (2.0 * a)
}

/// Time to travel `d` metres from rest to rest with speed limit `vmax` and
/// acceleration `a` (trapezoidal profile, triangular when too short to
/// reach `vmax`).
pub fn travel_time(d: f64, vmax: f64, a: f64) -> f64 {
    if d <= 0.0 {
        return 0.0;
    }
    if d >= vmax * vmax / a {
        d / vmax + vmax / a
    } else {
        2.0 * (d / a).sqrt()
    }
}

/// Highest speed reached on a trip of `d` metres.
pub fn peak_speed(d: f64, vmax: f64, a: f64) -> f64 {
    (a * d).sqrt().min(vmax)
}

/// One step of `dt` seconds toward `target` (metres) from `pos` with
/// signed velocity `vel`. Returns `(new_pos, new_vel, arrived)`.
///
/// The speed toward the target is the smallest of: the current speed plus
/// `a * dt`, the speed limit, and `sqrt(2 a d)` (the speed from which the
/// car can still stop in the remaining distance `d`). So the car never
/// overshoots, and it decelerates at about `a`. When the remaining distance
/// fits in one step the car lands exactly on the target with speed 0.
///
/// The caller must only give a target the car can stop at (ahead of it and
/// at least the stopping distance away); a moving car is never asked to
/// reverse.
pub fn step_toward(
    pos: f64,
    vel: f64,
    target: f64,
    vmax: f64,
    a: f64,
    dt: f64,
) -> (f64, f64, bool) {
    let d = target - pos;
    let dist = d.abs();
    if dist < 1e-9 {
        return (target, 0.0, true);
    }
    let dir = if d > 0.0 { 1.0 } else { -1.0 };
    let speed = (vel * dir).max(0.0);
    let s = (speed + a * dt).min(vmax).min((2.0 * a * dist).sqrt());
    if s * dt >= dist {
        return (target, 0.0, true);
    }
    (pos + dir * s * dt, dir * s, false)
}

/// One step of an emergency stop: decelerate at `a` toward speed 0.
/// Returns `(new_pos, new_vel)`.
pub fn step_brake(pos: f64, vel: f64, a: f64, dt: f64) -> (f64, f64) {
    let dir = if vel >= 0.0 { 1.0 } else { -1.0 };
    let speed = vel.abs();
    let s = (speed - a * dt).max(0.0);
    let avg = (speed + s) / 2.0;
    (pos + dir * avg * dt, dir * s)
}

/// Mechanical power at the sheave, W (positive: the motor drives;
/// negative: the load drives the motor, which can regenerate).
///
/// `car_and_load_kg` is the car plus its passengers, `vel` and `accel` are
/// signed (up positive). The motor force is the unbalanced weight, plus the
/// force to accelerate both masses, plus friction against the motion.
pub fn mechanical_power_w(spec: &CarSpec, car_and_load_kg: f64, vel: f64, accel: f64) -> f64 {
    if vel == 0.0 {
        return 0.0;
    }
    let sign = if vel > 0.0 { 1.0 } else { -1.0 };
    let force = (car_and_load_kg - spec.counterweight_kg) * G
        + (car_and_load_kg + spec.counterweight_kg) * accel
        + spec.friction_n * sign;
    force * vel
}

/// Split mechanical energy `joules` (signed, as from
/// [`mechanical_power_w`] times a time) into `(drawn, returned)`: what the
/// drive takes from the grid, and what a regenerative drive gives back.
/// A drive without regeneration burns the returned share in a resistor.
pub fn energy_split(spec: &CarSpec, joules: f64) -> (f64, f64) {
    if joules >= 0.0 {
        (joules / spec.drive_efficiency, 0.0)
    } else {
        (0.0, -joules * spec.regen_efficiency)
    }
}

/// Joules to kilowatt-hours.
pub fn kwh(joules: f64) -> f64 {
    joules / 3.6e6
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn travel_time_trapezoid_and_triangle() {
        let s = CarSpec::default();
        // One floor of 3.6 m never reaches 5 m/s (needs 25 m): triangle.
        let t1 = travel_time(3.6, s.rated_speed_mps, s.accel_mps2);
        assert!((t1 - 2.0 * 3.6f64.sqrt()).abs() < 1e-12);
        assert!((peak_speed(3.6, 5.0, 1.0) - 3.6f64.sqrt()).abs() < 1e-12);
        // Lobby to floor 39: 140.4 m, cruise 115.4 m at 5 m/s.
        let t39 = travel_time(140.4, 5.0, 1.0);
        assert!((t39 - (140.4 / 5.0 + 5.0)).abs() < 1e-12);
        assert_eq!(travel_time(0.0, 5.0, 1.0), 0.0);
        // The two profiles meet at d = v²/a.
        let edge = travel_time(25.0, 5.0, 1.0);
        assert!((edge - 10.0).abs() < 1e-12);
    }

    #[test]
    fn stepping_lands_exactly_and_never_overshoots_or_speeds() {
        for (from, to) in [(0.0, 3.6), (0.0, 140.4), (72.0, 3.6), (10.0, 10.5)] {
            let (mut pos, mut vel, mut t) = (from, 0.0, 0.0);
            let dir: f64 = if to > from { 1.0 } else { -1.0 };
            loop {
                let (p, v, arrived) = step_toward(pos, vel, to, 5.0, 1.0, 0.1);
                assert!(v.abs() <= 5.0 + 1e-9);
                assert!(
                    (p - from) * dir >= -1e-9 && (to - p) * dir >= -1e-9,
                    "overshoot"
                );
                pos = p;
                vel = v;
                t += 0.1;
                if arrived {
                    break;
                }
                assert!(t < 100.0, "never arrived");
            }
            assert_eq!((pos, vel), (to, 0.0));
            // Within a few steps of the closed form.
            let exact = travel_time((to - from).abs(), 5.0, 1.0);
            assert!((t - exact).abs() < 0.6, "{from}->{to}: {t} vs {exact}");
        }
    }

    #[test]
    fn braking_stops_within_the_stopping_distance() {
        let (mut p, mut v) = (50.0, 5.0);
        while v != 0.0 {
            (p, v) = step_brake(p, v, 1.5, 0.1);
        }
        assert!((p - 50.0 - stopping_distance(5.0, 1.5)).abs() < 0.05, "{p}");
    }

    #[test]
    fn counterweight_decides_who_does_the_work() {
        let s = CarSpec::default();
        // Empty car going up at constant speed: the counterweight (720 kg
        // heavier) pulls it, so the motor regenerates.
        assert!(mechanical_power_w(&s, s.car_mass_kg, 5.0, 0.0) < 0.0);
        // Full car going up: the motor works.
        assert!(mechanical_power_w(&s, s.car_mass_kg + 1600.0, 5.0, 0.0) > 0.0);
        // Empty car going down: the motor lifts the counterweight.
        assert!(mechanical_power_w(&s, s.car_mass_kg, -5.0, 0.0) > 0.0);
        // Balanced load (45%): only friction and acceleration remain.
        let balanced = s.counterweight_kg;
        let p = mechanical_power_w(&s, balanced, 5.0, 0.0);
        assert!((p - s.friction_n * 5.0).abs() < 1e-6);
        let (drawn, back) = energy_split(&s, -1000.0);
        assert_eq!((drawn, back), (0.0, 650.0));
        let (drawn, back) = energy_split(&s, 800.0);
        assert_eq!((drawn, back), (1000.0, 0.0));
        assert!((kwh(3.6e6) - 1.0).abs() < 1e-12);
    }
}
