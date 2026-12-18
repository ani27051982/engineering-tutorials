//! Group dispatch: which car answers which call.
//!
//! Every algorithm implements one trait, [`Dispatcher`] (the *Strategy*
//! pattern), and sees the group through a read-only snapshot,
//! [`GroupView`], so it cannot change a car behind the simulation's back.
//! The simulation turns its answers into commands to the cars.
//!
//! * [`NearestCar`]: the classic "figure of suitability" (Barney): a car
//!   coming toward the call in the call's direction scores best, then an
//!   idle car, then one coming toward it the other way; a car moving away
//!   scores 1. Distance decides ties. Cheap, blind to load and stops.
//! * [`Collective`]: directional collective control (SCAN/LOOK) for a
//!   group. Hall calls are not assigned: every car travelling in a call's
//!   direction stops for it, and an idle car goes to the nearest call no
//!   one is heading for. Fair (no call waits more than about two sweeps)
//!   but cars bunch, all chasing the same calls.
//! * [`Etd`]: estimated time to destination. For each car it plans the
//!   car's whole itinerary with and without the new call and adds the new
//!   passenger's estimated wait, the delay the extra stop causes everyone
//!   already assigned to that car, and a penalty for a nearly full car. The
//!   cheapest car wins and the assignment is final (the hall lantern shows
//!   it at once).
//! * [`DestinationDispatch`]: passengers key in their destination at a
//!   panel in the lobby or on the floor and are told which car to take.
//!   Knowing destinations, the cost sees that two people for floor 27 can
//!   share one stop, so people are grouped by destination and each car
//!   makes fewer stops per round trip, which is where the extra capacity
//!   comes from.
//! * [`GreedyNearest`]: "serve the closest waiting call first" (like
//!   shortest-seek-time-first for disks). Efficient on paper, but a far
//!   floor can starve while nearer calls keep arriving; its `ageing_s_per_s`
//!   lets a call's priority grow with its age, which bounds the wait.
//!
//! Zoning (cars restricted to a band of floors) and parking (where idle
//! cars wait) are building policies in [`crate::sim`], applied on top of
//! any of these.
//!
//! Author: Animesh Kumar Dubey

use crate::car::{bit, Dir, Floor};
use crate::physics;

/// Timings a dispatcher needs to estimate travel and stops.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Timing {
    /// Floor height, m.
    pub floor_h: f64,
    /// Rated speed, m/s.
    pub vmax: f64,
    /// Acceleration, m/s².
    pub accel: f64,
    /// Time lost per stop: doors open, minimum dwell, doors close, s.
    pub stop_s: f64,
    /// Time per person getting in or out, s.
    pub transfer_s: f64,
}

impl Timing {
    /// Rest-to-rest travel over `floors` floors.
    pub fn travel(&self, floors: u32) -> f64 {
        physics::travel_time(floors as f64 * self.floor_h, self.vmax, self.accel)
    }
}

/// A read-only snapshot of one car, as the dispatcher sees it.
#[derive(Debug, Clone, PartialEq)]
pub struct CarView {
    /// Car index.
    pub id: usize,
    /// In normal service and may take calls.
    pub available: bool,
    /// Nearest floor the car can still stop at (its floor when stopped).
    pub start: Floor,
    /// Whether a call at `start` can still be served without moving.
    pub at_start: bool,
    /// Direction of travel, or of its next trip; `None` when idle with no
    /// work.
    pub heading: Option<Dir>,
    /// Car calls (destinations of the people inside).
    pub car_calls: u64,
    /// Pick-ups assigned to this car, per direction (hall calls and
    /// destination-dispatch pick-ups).
    pub pickups: [u64; 2],
    /// Destinations of destination-dispatch passengers assigned but not
    /// yet on board.
    pub drops: u64,
    /// People inside.
    pub riders: u32,
    /// Destination of each person inside.
    pub rider_dests: Vec<Floor>,
    /// Destination-dispatch passengers assigned and waiting:
    /// `(from, direction, to)`.
    pub assigned: Vec<(Floor, Dir, Floor)>,
    /// People assigned and still waiting (destination dispatch).
    pub assigned_waiting: u32,
    /// Rated load in people.
    pub capacity: u32,
    /// Loaded past the bypass threshold: it takes no new hall calls.
    pub full: bool,
    /// Floors this car serves.
    pub zone: u64,
    /// The bank (group of cars with one set of hall buttons) it belongs to.
    pub bank: usize,
}

/// What the dispatcher sees of the whole group.
#[derive(Debug, Clone)]
pub struct GroupView<'a> {
    /// Virtual time, s.
    pub now: f64,
    /// Every car.
    pub cars: &'a [CarView],
    /// Number of floors.
    pub floors: Floor,
    /// Travel and stop times.
    pub timing: Timing,
}

/// A call to place: a hall call (destination unknown) or a destination
/// request (destination known).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Call {
    /// Floor of the call.
    pub floor: Floor,
    /// Direction of travel.
    pub dir: Dir,
    /// Destination, if keyed in at a destination panel.
    pub dest: Option<Floor>,
    /// Seconds since the call was registered.
    pub age_s: f64,
    /// The bank whose buttons were pressed (0 without zoning).
    pub bank: usize,
}

/// A dispatch algorithm.
pub trait Dispatcher: Send {
    /// Name used in reports.
    fn name(&self) -> String;
    /// Whether passengers key in destinations at the hall (destination
    /// dispatch) instead of pressing up or down.
    fn destination_entry(&self) -> bool {
        false
    }
    /// Whether hall calls stay shared (any car in the direction stops)
    /// rather than assigned to one car.
    fn shared_calls(&self) -> bool {
        false
    }
    /// Choose a car for `call`, or `None` to leave it for later (shared
    /// calls, or no car available).
    fn assign(&mut self, call: &Call, view: &GroupView) -> Option<usize>;
    /// An idle car with nothing to do asks for work: return the index of
    /// one of `pending` (unassigned calls) for it, or `None`.
    fn pick_for_idle(
        &mut self,
        _car: usize,
        _pending: &[Call],
        _view: &GroupView,
    ) -> Option<usize> {
        None
    }
}

fn eligible(c: &CarView, call: &Call) -> bool {
    c.available
        && c.bank == call.bank
        // A loaded car takes no hall calls (load bypass), and a car never
        // gets more destination passengers than it can carry.
        && !(c.full && call.dest.is_none())
        && (call.dest.is_none() || c.riders < c.capacity)
        && c.zone & bit(call.floor) != 0
        && call.dest.is_none_or(|d| c.zone & bit(d) != 0)
}

/// One stop of a planned itinerary.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Visit {
    /// Floor.
    pub floor: Floor,
    /// Direction of travel when the car leaves it (the lantern).
    pub dir: Dir,
    /// Estimated arrival, seconds from now.
    pub at_s: f64,
}

/// Plan the order in which `car` will visit its stops (plus `extra_any`
/// floors served in either direction and `extra` pick-ups), the way the
/// car itself drives: keep going while there is something ahead, serve
/// stops in the travel direction on the way, turn at the farthest call for
/// the other direction, then sweep back (LOOK).
pub fn plan(car: &CarView, t: &Timing, extra_any: u64, extra: [u64; 2]) -> Vec<Visit> {
    let mut any = car.car_calls | car.drops | extra_any;
    let mut dirs = [car.pickups[0] | extra[0], car.pickups[1] | extra[1]];
    let mut out = Vec::new();
    let mut pos = car.start;
    let mut time = 0.0;
    let mut inclusive = car.at_start;
    let all = |a: u64, d: &[u64; 2]| a | d[0] | d[1];
    let mut dir = match car.heading {
        Some(d) => d,
        None => {
            // Head toward the nearest stop.
            let stops = all(any, &dirs);
            if stops == 0 {
                return out;
            }
            let above = stops & ahead_mask(Dir::Up, pos, false);
            let below = stops & ahead_mask(Dir::Down, pos, false);
            let du = if above != 0 {
                above.trailing_zeros() as i32 - pos as i32
            } else {
                i32::MAX
            };
            let dd = if below != 0 {
                pos as i32 - (63 - below.leading_zeros() as i32)
            } else {
                i32::MAX
            };
            // A stop right here at the start, or the nearer stop above,
            // sends the car up; ties go up.
            if (stops & bit(pos) != 0 && car.at_start) || du <= dd {
                Dir::Up
            } else {
                Dir::Down
            }
        }
    };
    for _sweep in 0..6 {
        if all(any, &dirs) == 0 {
            break;
        }
        let ahead = ahead_mask(dir, pos, inclusive);
        // Stops served on the way in this direction.
        let mut same = (any | dirs[dir.idx()]) & ahead;
        while same != 0 {
            let f = nearest(dir, same);
            same &= !bit(f);
            time += t.travel(pos.abs_diff(f) as u32);
            time += t.stop_s;
            pos = f;
            any &= !bit(f);
            dirs[dir.idx()] &= !bit(f);
            // If nothing is left beyond this floor, the car turns here and
            // also serves a call for the other direction at this floor.
            let beyond = all(any, &dirs) & ahead_mask(dir, f, false);
            let mut lantern = dir;
            if beyond == 0 && dirs[dir.opposite().idx()] & bit(f) != 0 {
                dirs[dir.opposite().idx()] &= !bit(f);
                lantern = dir.opposite();
            }
            out.push(Visit {
                floor: f,
                dir: lantern,
                at_s: time,
            });
        }
        // Turn at the farthest call for the other direction ahead.
        let opp = dirs[dir.opposite().idx()] & ahead_mask(dir, pos, inclusive && out.is_empty());
        if opp != 0 {
            let f = farthest(dir, opp);
            time += t.travel(pos.abs_diff(f) as u32) + t.stop_s;
            pos = f;
            dirs[dir.opposite().idx()] &= !bit(f);
            any &= !bit(f);
            out.push(Visit {
                floor: f,
                dir: dir.opposite(),
                at_s: time,
            });
        }
        dir = dir.opposite();
        inclusive = false;
    }
    out
}

/// Floors strictly beyond `pos` in direction `d` (and `pos` itself when
/// `inclusive`).
pub fn ahead_mask(d: Dir, pos: Floor, inclusive: bool) -> u64 {
    let below_and_at = if pos >= 63 {
        u64::MAX
    } else {
        (1u64 << (pos + 1)) - 1
    };
    let below = below_and_at & !bit(pos);
    let m = match d {
        Dir::Up => !below_and_at,
        Dir::Down => below,
    };
    if inclusive {
        m | bit(pos)
    } else {
        m
    }
}

/// The floor of `mask` reached first going `d`.
pub fn nearest(d: Dir, mask: u64) -> Floor {
    match d {
        Dir::Up => mask.trailing_zeros() as Floor,
        Dir::Down => (63 - mask.leading_zeros()) as Floor,
    }
}

/// The floor of `mask` reached last going `d`.
pub fn farthest(d: Dir, mask: u64) -> Floor {
    nearest(d.opposite(), mask)
}

/// What inserting a call into a car's itinerary costs.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Insertion {
    /// Estimated wait of the new passenger, s.
    pub wait_s: f64,
    /// Estimated ride of the new passenger (0 when the destination is
    /// unknown), s.
    pub ride_s: f64,
    /// Extra time imposed on the people already inside or assigned,
    /// summed over those people, s.
    pub delay_s: f64,
    /// Most people in the car while the new passenger rides (destination
    /// known), or before the pick-up (hall call).
    pub peak_load: u32,
}

fn stop_weights(car: &CarView, v: &Visit) -> f64 {
    let mut w = car.rider_dests.iter().filter(|&&d| d == v.floor).count();
    w += car
        .assigned
        .iter()
        .filter(|&&(f, d, to)| (f == v.floor && d == v.dir) || to == v.floor)
        .count();
    if car.pickups[v.dir.idx()] & bit(v.floor) != 0
        && !car
            .assigned
            .iter()
            .any(|&(f, d, _)| f == v.floor && d == v.dir)
    {
        w += 1; // a hall call: at least one person
    }
    w.max(1) as f64
}

/// Estimate inserting `call` into `car`'s itinerary: the new passenger's
/// wait and ride, the delay to everyone already inside or assigned
/// (weighted by how many people each stop serves), and the peak load
/// along the way.
pub fn insertion_cost(car: &CarView, t: &Timing, call: &Call) -> Insertion {
    let before = plan(car, t, 0, [0, 0]);
    let mut extra = [0u64, 0u64];
    extra[call.dir.idx()] = bit(call.floor);
    let extra_any = call.dest.map_or(0, bit);
    let after = plan(car, t, extra_any, extra);
    let pick_i = after
        .iter()
        .position(|v| v.floor == call.floor && v.dir == call.dir)
        .or_else(|| after.iter().position(|v| v.floor == call.floor));
    let wait_s = pick_i.map_or(600.0, |i| after[i].at_s - t.stop_s);
    let drop_i = match (call.dest, pick_i) {
        (Some(d), Some(p)) => after
            .iter()
            .enumerate()
            .skip(p + 1)
            .find(|(_, v)| v.floor == d)
            .map(|(i, _)| i),
        _ => None,
    };
    let ride_s = match (call.dest, pick_i, drop_i) {
        (Some(_), Some(p), Some(q)) => after[q].at_s - after[p].at_s - t.stop_s,
        (Some(_), _, _) => 300.0,
        _ => 0.0,
    };
    let mut delay_s = 0.0;
    for b in &before {
        if let Some(a) = after.iter().find(|a| a.floor == b.floor && a.dir == b.dir) {
            delay_s += (a.at_s - b.at_s).max(0.0) * stop_weights(car, b);
        }
    }
    // Load along the route: people out first, then in.
    let mut inside: Vec<Floor> = car.rider_dests.clone();
    let mut pending: Vec<(Floor, Dir, Floor)> = car.assigned.clone();
    let mut peak_load = inside.len() as u32;
    let mut new_in = false;
    for (k, v) in after.iter().enumerate() {
        inside.retain(|&d| d != v.floor);
        if new_in && call.dest == Some(v.floor) {
            new_in = false;
        }
        let mut j = 0;
        while j < pending.len() {
            let (f, d, to) = pending[j];
            if f == v.floor && (d == v.dir || after[k..].iter().all(|x| x.floor != f || x.dir != d))
            {
                inside.push(to);
                pending.remove(j);
            } else {
                j += 1;
            }
        }
        if Some(k) == pick_i {
            new_in = call.dest.is_some();
            let load = inside.len() as u32 + 1;
            peak_load = peak_load.max(load);
        }
        if new_in {
            peak_load = peak_load.max(inside.len() as u32 + 1);
        }
        if pick_i.is_some_and(|p| k >= p) && !new_in {
            break;
        }
    }
    Insertion {
        wait_s,
        ride_s,
        delay_s,
        peak_load,
    }
}

/// Nearest car by figure of suitability.
#[derive(Debug, Default, Clone)]
pub struct NearestCar;

impl Dispatcher for NearestCar {
    fn name(&self) -> String {
        "nearest car".into()
    }
    fn assign(&mut self, call: &Call, view: &GroupView) -> Option<usize> {
        let n = view.floors as i32;
        let mut best: Option<(i32, i32, usize)> = None;
        for c in view.cars.iter().filter(|c| eligible(c, call)) {
            let d = (c.start as i32 - call.floor as i32).abs();
            let toward = match c.heading {
                Some(Dir::Up) => call.floor >= c.start,
                Some(Dir::Down) => call.floor <= c.start,
                None => true,
            };
            let fs = match c.heading {
                None => n + 1 - d,
                Some(h) if toward && h == call.dir => n + 2 - d,
                Some(_) if toward => n + 1 - d,
                Some(_) => 1,
            };
            let key = (fs, -d, usize::MAX - c.id);
            if best.is_none_or(|b| (key.0, key.1, key.2) > (b.0, b.1, usize::MAX - b.2)) {
                best = Some((fs, -d, c.id));
            }
        }
        best.map(|b| b.2)
    }
}

/// Directional collective control for the group (shared calls).
#[derive(Debug, Default, Clone)]
pub struct Collective;

impl Dispatcher for Collective {
    fn name(&self) -> String {
        "collective (LOOK)".into()
    }
    fn shared_calls(&self) -> bool {
        true
    }
    fn assign(&mut self, _call: &Call, _view: &GroupView) -> Option<usize> {
        None
    }
    fn pick_for_idle(&mut self, car: usize, pending: &[Call], view: &GroupView) -> Option<usize> {
        let c = &view.cars[car];
        pending
            .iter()
            .enumerate()
            .filter(|(_, p)| eligible(c, p))
            .min_by_key(|(i, p)| (c.start.abs_diff(p.floor), *i))
            .map(|(i, _)| i)
    }
}

/// Estimated time to destination with a cost function.
#[derive(Debug, Clone)]
pub struct Etd {
    /// Weight of the delay caused to passengers already assigned.
    pub delay_weight: f64,
    /// Load (share of rated people) above which a car is penalised.
    pub full_share: f64,
}

impl Default for Etd {
    fn default() -> Self {
        Etd {
            delay_weight: 1.0,
            full_share: 0.8,
        }
    }
}

/// The ETD cost of giving `call` to `car` (lower is better).
pub fn etd_cost(car: &CarView, t: &Timing, call: &Call, delay_weight: f64, full_share: f64) -> f64 {
    let ins = insertion_cost(car, t, call);
    let limit = (car.capacity as f64 * full_share).floor() as u32;
    if call.dest.is_some() && ins.peak_load > limit {
        // Destination known: never promise a seat the car may not have
        // (the share below 1.0 leaves room for heavier than average people).
        return f64::INFINITY;
    }
    let full = if ins.peak_load > limit {
        120.0 * (ins.peak_load - limit) as f64
    } else {
        0.0
    };
    ins.wait_s + ins.ride_s + delay_weight * ins.delay_s + full
}

fn cheapest(view: &GroupView, call: &Call, cost: impl Fn(&CarView) -> f64) -> Option<usize> {
    let mut best: Option<(f64, usize)> = None;
    for c in view.cars.iter().filter(|c| eligible(c, call)) {
        let x = cost(c);
        if x.is_finite() && best.is_none_or(|(b, _)| x < b) {
            best = Some((x, c.id));
        }
    }
    best.map(|b| b.1)
}

impl Dispatcher for Etd {
    fn name(&self) -> String {
        "ETD (cost function)".into()
    }
    fn assign(&mut self, call: &Call, view: &GroupView) -> Option<usize> {
        let (w, f) = (self.delay_weight, self.full_share);
        cheapest(view, call, |c| etd_cost(c, &view.timing, call, w, f))
    }
}

/// Destination dispatch: destinations keyed in at the hall, passengers
/// grouped by destination into cars.
#[derive(Debug, Clone)]
pub struct DestinationDispatch {
    /// The same cost as ETD, with the destination known.
    pub etd: Etd,
}

impl Default for DestinationDispatch {
    fn default() -> Self {
        DestinationDispatch {
            etd: Etd {
                delay_weight: 1.0,
                full_share: 0.9,
            },
        }
    }
}

impl Dispatcher for DestinationDispatch {
    fn name(&self) -> String {
        "destination dispatch".into()
    }
    fn destination_entry(&self) -> bool {
        true
    }
    fn assign(&mut self, call: &Call, view: &GroupView) -> Option<usize> {
        let (w, f) = (self.etd.delay_weight, self.etd.full_share);
        cheapest(view, call, |c| etd_cost(c, &view.timing, call, w, f))
    }
}

/// Serve the closest waiting call first, optionally with ageing.
#[derive(Debug, Clone, Default)]
pub struct GreedyNearest {
    /// Seconds of priority a call gains per second it waits (0 = no
    /// ageing: the starvation bug).
    pub ageing_s_per_s: f64,
}

impl Dispatcher for GreedyNearest {
    fn name(&self) -> String {
        if self.ageing_s_per_s > 0.0 {
            format!("closest call first, ageing {}", self.ageing_s_per_s)
        } else {
            "closest call first".into()
        }
    }
    fn assign(&mut self, _call: &Call, _view: &GroupView) -> Option<usize> {
        None
    }
    fn pick_for_idle(&mut self, car: usize, pending: &[Call], view: &GroupView) -> Option<usize> {
        let c = &view.cars[car];
        let t = &view.timing;
        let mut best: Option<(f64, usize)> = None;
        for (i, p) in pending.iter().enumerate().filter(|(_, p)| eligible(c, p)) {
            let score = t.travel(c.start.abs_diff(p.floor) as u32) - self.ageing_s_per_s * p.age_s;
            if best.is_none_or(|(b, _)| score < b) {
                best = Some((score, i));
            }
        }
        best.map(|b| b.1)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn timing() -> Timing {
        Timing {
            floor_h: 3.6,
            vmax: 5.0,
            accel: 1.0,
            stop_s: 6.4,
            transfer_s: 1.0,
        }
    }

    fn idle(id: usize, floor: Floor) -> CarView {
        CarView {
            id,
            available: true,
            start: floor,
            at_start: true,
            heading: None,
            car_calls: 0,
            pickups: [0, 0],
            drops: 0,
            riders: 0,
            rider_dests: Vec::new(),
            assigned: Vec::new(),
            assigned_waiting: 0,
            capacity: 21,
            full: false,
            zone: u64::MAX,
            bank: 0,
        }
    }

    fn call(floor: Floor, dir: Dir, dest: Option<Floor>) -> Call {
        Call {
            floor,
            dir,
            dest,
            age_s: 0.0,
            bank: 0,
        }
    }

    #[test]
    fn masks() {
        assert_eq!(ahead_mask(Dir::Up, 3, false) & 0xFF, 0b1111_0000);
        assert_eq!(ahead_mask(Dir::Up, 3, true) & 0xFF, 0b1111_1000);
        assert_eq!(ahead_mask(Dir::Down, 3, false), 0b0111);
        assert_eq!(ahead_mask(Dir::Down, 0, false), 0);
        assert_eq!(nearest(Dir::Up, 0b1010_0000), 5);
        assert_eq!(nearest(Dir::Down, 0b1010_0000), 7);
        assert_eq!(farthest(Dir::Up, 0b1010_0000), 7);
    }

    #[test]
    fn plan_follows_look() {
        let t = timing();
        let mut c = idle(0, 5);
        c.heading = Some(Dir::Up);
        c.at_start = false;
        c.car_calls = bit(9) | bit(2);
        c.pickups[1] = bit(12); // someone at 12 going down: the turn point
        c.pickups[0] = bit(7);
        let p = plan(&c, &t, 0, [0, 0]);
        let floors: Vec<(Floor, Dir)> = p.iter().map(|v| (v.floor, v.dir)).collect();
        assert_eq!(
            floors,
            vec![(7, Dir::Up), (9, Dir::Up), (12, Dir::Down), (2, Dir::Down)]
        );
        assert!(p.windows(2).all(|w| w[0].at_s < w[1].at_s));
    }

    #[test]
    fn nearest_car_prefers_a_car_coming_toward_the_call() {
        let t = timing();
        let mut a = idle(0, 10);
        a.heading = Some(Dir::Down); // moving away from a call at 20 going up
        let mut b = idle(1, 2);
        b.heading = Some(Dir::Up); // coming up toward 20
        let cars = vec![a, b];
        let view = GroupView {
            now: 0.0,
            cars: &cars,
            floors: 40,
            timing: t,
        };
        assert_eq!(NearestCar.assign(&call(20, Dir::Up, None), &view), Some(1));
    }

    #[test]
    fn etd_avoids_loading_a_busy_car_and_dd_groups_destinations() {
        let t = timing();
        // Both at the lobby; car 0 already has 10 people for floor 30.
        let mut a = idle(0, 0);
        a.drops = bit(30);
        a.pickups[0] = bit(0);
        a.assigned_waiting = 10;
        a.assigned = vec![(0, Dir::Up, 30); 10];
        let b = idle(1, 0);
        let cars = vec![a, b];
        let view = GroupView {
            now: 0.0,
            cars: &cars,
            floors: 40,
            timing: t,
        };
        // Someone for floor 30: car 0 already stops there, no extra stop.
        let mut dd = DestinationDispatch::default();
        assert_eq!(dd.assign(&call(0, Dir::Up, Some(30)), &view), Some(0));
        // Someone for floor 8: car 0 would delay ten people by a stop.
        assert_eq!(dd.assign(&call(0, Dir::Up, Some(8)), &view), Some(1));
    }

    #[test]
    fn zones_and_availability_are_respected() {
        let t = timing();
        let mut low = idle(0, 0);
        low.zone = 0x000F_FFFF; // floors 0..19
        let mut high = idle(1, 0);
        high.zone = 1 | !0x000F_FFFFu64; // lobby and 20 up
                                         // One bank of buttons for this test (the zone masks decide).
        let cars = vec![low, high];
        let view = GroupView {
            now: 0.0,
            cars: &cars,
            floors: 40,
            timing: t,
        };
        let mut e = Etd::default();
        assert_eq!(e.assign(&call(0, Dir::Up, Some(30)), &view), Some(1));
        assert_eq!(e.assign(&call(0, Dir::Up, Some(5)), &view), Some(0));
        assert_eq!(e.assign(&call(25, Dir::Down, None), &view), Some(1));
        let mut off = cars.clone();
        off[1].available = false;
        let view = GroupView {
            now: 0.0,
            cars: &off,
            floors: 40,
            timing: t,
        };
        assert_eq!(e.assign(&call(25, Dir::Down, None), &view), None);
    }

    #[test]
    fn greedy_picks_the_closest_unless_a_call_has_aged() {
        let t = timing();
        let cars = vec![idle(0, 2)];
        let view = GroupView {
            now: 0.0,
            cars: &cars,
            floors: 40,
            timing: t,
        };
        let pending = vec![
            Call {
                floor: 39,
                dir: Dir::Down,
                dest: None,
                age_s: 200.0,
                bank: 0,
            },
            Call {
                floor: 3,
                dir: Dir::Up,
                dest: None,
                age_s: 5.0,
                bank: 0,
            },
        ];
        assert_eq!(
            GreedyNearest {
                ageing_s_per_s: 0.0
            }
            .pick_for_idle(0, &pending, &view),
            Some(1)
        );
        assert_eq!(
            GreedyNearest {
                ageing_s_per_s: 0.5
            }
            .pick_for_idle(0, &pending, &view),
            Some(0)
        );
        assert_eq!(Collective.pick_for_idle(0, &pending, &view), Some(1));
    }
}
