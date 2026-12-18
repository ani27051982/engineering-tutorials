//! Capacity planning: how many cars a building needs.
//!
//! The classic up-peak round trip time (RTT) model, as found in lift
//! traffic design textbooks and guides. During the morning up-peak every
//! car leaves the lobby with `P` people, makes `S` probable stops on the
//! way up, reaches a highest reversal floor `H`, and comes straight back:
//!
//! ```text
//! S   = N (1 - (1 - 1/N)^P)              probable stops above the lobby
//! H   = N - sum_{i=1}^{N-1} (i/N)^P      highest reversal floor
//! RTT = 2 H tv + (S + 1) ts + 2 P tp     (+ 2 E tv for an express zone)
//! interval = RTT / L                      L cars
//! HC5 = 300 P L / RTT                     people carried in 5 minutes
//! ```
//!
//! `tv` is the time to pass one floor at rated speed, `ts` the time lost
//! per stop (accelerating, braking, doors), `tp` the time per person to
//! get in or out, `E` the floors run past at speed to reach a high zone.
//! `P` is usually taken as 80% of the rated load, because cars rarely
//! leave the lobby completely full.
//!
//! The model ignores interfloor traffic, assumes random destinations and
//! only describes up-peak, so it is a sizing tool, not a promise. The
//! simulation in [`crate::sim`] checks it.
//!
//! Author: Animesh Kumar Dubey

use crate::physics::{travel_time, CarSpec};
use crate::rng::round_to;

/// Inputs of the round trip time model.
#[derive(Debug, Clone, PartialEq)]
pub struct UpPeakInput {
    /// Floors served above the lobby (N).
    pub floors_served: u32,
    /// Floors run past at speed before the first served floor (E), for
    /// a high-rise zone; 0 for a single group.
    pub express_floors: u32,
    /// Floor height, m.
    pub floor_h: f64,
    /// The car.
    pub spec: CarSpec,
    /// Share of the rated load a car leaves the lobby with.
    pub load_factor: f64,
}

impl UpPeakInput {
    /// The lesson's tower: 39 floors above the lobby, 3.6 m floors, the
    /// default car, 80% loading.
    pub fn tower() -> UpPeakInput {
        UpPeakInput {
            floors_served: 39,
            express_floors: 0,
            floor_h: 3.6,
            spec: CarSpec::default(),
            load_factor: 0.8,
        }
    }
}

/// Outputs of the model for `cars` cars.
#[derive(Debug, Clone, PartialEq)]
pub struct UpPeakResult {
    /// Cars in the group (L).
    pub cars: u32,
    /// People per trip (P).
    pub people_per_trip: f64,
    /// Probable stops (S).
    pub probable_stops: f64,
    /// Highest reversal floor (H).
    pub reversal_floor: f64,
    /// Round trip time, s.
    pub rtt_s: f64,
    /// Average time between departures from the lobby, s.
    pub interval_s: f64,
    /// Up-peak handling capacity, people per 5 minutes.
    pub hc5: f64,
}

impl UpPeakResult {
    /// Handling capacity as a share of `population`, %.
    pub fn hc5_pct(&self, population: u32) -> f64 {
        round_to(100.0 * self.hc5 / population as f64, 1)
    }
}

/// Run the round trip time model for `cars` cars.
pub fn up_peak(input: &UpPeakInput, cars: u32) -> UpPeakResult {
    let n = input.floors_served as f64;
    let p = (input.spec.capacity_people as f64 * input.load_factor)
        .floor()
        .max(1.0);
    let s = n * (1.0 - (1.0 - 1.0 / n).powf(p));
    let mut sum = 0.0;
    for i in 1..input.floors_served {
        sum += (i as f64 / n).powf(p);
    }
    let h = n - sum;
    let spec = &input.spec;
    let tv = input.floor_h / spec.rated_speed_mps;
    let one_floor = travel_time(input.floor_h, spec.rated_speed_mps, spec.accel_mps2);
    let ts = one_floor - tv + spec.door_open_s + spec.door_close_s;
    let tp = spec.transfer_s;
    let rtt = 2.0 * (h + input.express_floors as f64) * tv + (s + 1.0) * ts + 2.0 * p * tp;
    UpPeakResult {
        cars,
        people_per_trip: p,
        probable_stops: round_to(s, 2),
        reversal_floor: round_to(h, 2),
        rtt_s: round_to(rtt, 1),
        interval_s: round_to(rtt / cars as f64, 1),
        hc5: round_to(300.0 * p * cars as f64 / rtt, 1),
    }
}

/// A design target.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Target {
    /// Up-peak handling capacity wanted, % of population per 5 minutes.
    /// Figures around 12% to 15% are commonly quoted for single-tenant
    /// offices; check your local guide and the tenant.
    pub hc5_pct: f64,
    /// Longest acceptable average interval, s (about 30 s is a common
    /// "good" office figure).
    pub max_interval_s: f64,
}

/// The default target used in the lesson: 12% and 30 s.
pub const OFFICE: Target = Target {
    hc5_pct: 12.0,
    max_interval_s: 30.0,
};

/// Smallest group (up to `max_cars`) that meets `target` for
/// `population`, or `None`.
pub fn cars_needed(
    input: &UpPeakInput,
    population: u32,
    target: Target,
    max_cars: u32,
) -> Option<UpPeakResult> {
    (1..=max_cars).map(|l| up_peak(input, l)).find(|r| {
        r.hc5 >= target.hc5_pct / 100.0 * population as f64 && r.interval_s <= target.max_interval_s
    })
}

/// One way to split the tower into banks (zones), each its own group.
#[derive(Debug, Clone, PartialEq)]
pub struct BankPlan {
    /// Number of banks.
    pub banks: u32,
    /// Per bank, lowest to highest: floors served (first, last) and the
    /// smallest group meeting the target (None: more than 8 cars, about
    /// the most one group can have around one lobby).
    pub groups: Vec<((u32, u32), Option<UpPeakResult>)>,
}

impl BankPlan {
    /// Total cars, if every bank can meet the target.
    pub fn total_cars(&self) -> Option<u32> {
        self.groups
            .iter()
            .map(|(_, g)| g.as_ref().map(|r| r.cars))
            .sum()
    }
}

/// Split the tower's 39 upper floors into `banks` stacked zones, people
/// spread evenly, and size each zone for `target`.
pub fn plan_tower(population: u32, banks: u32, target: Target) -> BankPlan {
    let floors = 39u32;
    let mut groups = Vec::new();
    let mut first = 1;
    for b in 0..banks {
        let n = floors / banks + u32::from(b < floors % banks);
        let last = first + n - 1;
        let input = UpPeakInput {
            floors_served: n,
            express_floors: first - 1,
            ..UpPeakInput::tower()
        };
        let pop = population * n / floors;
        groups.push(((first, last), cars_needed(&input, pop, target, 8)));
        first = last + 1;
    }
    BankPlan { banks, groups }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stops_and_reversal_floor_behave() {
        let r = up_peak(&UpPeakInput::tower(), 8);
        // 16 people over 39 floors: a little under 16 stops, reversal near the top.
        assert_eq!(r.people_per_trip, 16.0);
        assert!(
            r.probable_stops > 12.0 && r.probable_stops < 16.0,
            "{}",
            r.probable_stops
        );
        assert!(
            r.reversal_floor > 36.0 && r.reversal_floor < 39.0,
            "{}",
            r.reversal_floor
        );
        // One person: exactly one stop, reversal on average in the middle.
        let one = UpPeakInput {
            load_factor: 0.0,
            ..UpPeakInput::tower()
        };
        let r1 = up_peak(&one, 1);
        assert!((r1.probable_stops - 1.0).abs() < 1e-9);
        assert!((r1.reversal_floor - 20.0).abs() < 1e-9);
    }

    #[test]
    fn more_cars_shorten_the_interval_and_raise_capacity() {
        let a = up_peak(&UpPeakInput::tower(), 4);
        let b = up_peak(&UpPeakInput::tower(), 8);
        assert_eq!(a.rtt_s, b.rtt_s);
        assert!(b.interval_s < a.interval_s);
        assert!((b.hc5 - 2.0 * a.hc5).abs() < 0.2);
    }

    #[test]
    fn zoning_beats_one_big_group_for_a_tall_busy_tower() {
        let one = plan_tower(3900, 1, OFFICE);
        assert_eq!(
            one.total_cars(),
            None,
            "8 cars cannot serve 3,900 people on 39 floors"
        );
        let three = plan_tower(3900, 3, OFFICE);
        assert!(three.total_cars().is_some());
        assert_eq!(three.groups.last().unwrap().0, (27, 39));
        assert!(plan_tower(1000, 1, OFFICE).total_cars().is_some());
    }
}
