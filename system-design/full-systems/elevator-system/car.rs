//! One elevator car: its state machine, its motion, its doors, its load,
//! and the safety invariants an independent observer checks every step.
//!
//! The car is a state machine with eight states:
//!
//! ```text
//!            Depart(dir)                  Arrived
//!   Idle ─────────────────► MovingUp/Down ───────► Idle
//!    │ ▲                                            │
//!    │ └──── DoorsFullyClosed ── DoorsClosing ◄──┐  │ OpenDoors
//!    │                              │   ▲        │  ▼
//!    │                       Reopen │   │ Close  DoorsOpening
//!    │                              ▼   │           │ DoorsFullyOpen
//!    │                        DoorsOpening       DoorsOpen
//!    │
//!    └─ any state ── Fault ──► OutOfService ── Repair ──► Idle
//!       any state ── FireRecall ──► FireService ── FireReset ──► Idle
//!       (a broken car stays OutOfService, one that only lacks power joins)
//! ```
//!
//! Every change of state goes through [`Car::apply`], which refuses an
//! event that is not allowed in the current state or would break a safety
//! rule (depart with the doors not closed, open the doors while moving or
//! away from a floor). Motion goes through [`Car::drive`] and
//! [`Car::brake`], which refuse to move a car whose doors are not closed,
//! and boarding goes through [`Car::board`], which refuses a passenger the
//! car has no room or weight for. This is the *State* pattern done with an
//! enum and one transition table: the whole legal graph is in one `match`.
//!
//! [`Car::check_invariants`] is the independent observer: it looks at the
//! true position (not what the car's encoder believes) and reports every
//! rule broken. The simulation runs it after every step and counts the
//! violations; every test and the load test require the count to be 0
//! (except the tests that demonstrate a bug on purpose).
//!
//! Author: Animesh Kumar Dubey

use crate::physics::{self, CarSpec};

/// A floor number; 0 is the lobby. At most 64 floors, so a set of floors
/// is one `u64` bit mask.
pub type Floor = u8;

/// The safety rule: doors are never open more than this away from a floor
/// level, metres. [`Car::check_invariants`] holds every car to it.
pub const MAX_OFF_LEVEL_M: f64 = 0.02;

/// What the car's own door zone sensor accepts, metres. It has to be
/// stricter than [`MAX_OFF_LEVEL_M`]: a check as wide as the rule, or
/// wider, lets a car open right on the edge of it or past it.
pub const DOOR_ZONE_M: f64 = 0.015;

/// The bit of floor `f` in a floor mask.
pub fn bit(f: Floor) -> u64 {
    1u64 << f
}

/// Travel direction.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Dir {
    /// Toward higher floors.
    Up,
    /// Toward lower floors.
    Down,
}

impl Dir {
    /// +1 for up, -1 for down.
    pub fn sign(self) -> f64 {
        match self {
            Dir::Up => 1.0,
            Dir::Down => -1.0,
        }
    }
    /// The other direction.
    pub fn opposite(self) -> Dir {
        match self {
            Dir::Up => Dir::Down,
            Dir::Down => Dir::Up,
        }
    }
    /// 0 for up, 1 for down (index into per-direction arrays).
    pub fn idx(self) -> usize {
        match self {
            Dir::Up => 0,
            Dir::Down => 1,
        }
    }
    /// `"up"` or `"down"`.
    pub fn name(self) -> &'static str {
        match self {
            Dir::Up => "up",
            Dir::Down => "down",
        }
    }
    /// The direction from `from` to `to` (`None` when equal).
    pub fn between(from: Floor, to: Floor) -> Option<Dir> {
        match to.cmp(&from) {
            std::cmp::Ordering::Greater => Some(Dir::Up),
            std::cmp::Ordering::Less => Some(Dir::Down),
            std::cmp::Ordering::Equal => None,
        }
    }
}

/// The car's state.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum CarState {
    /// Stopped at a floor, doors closed, ready.
    Idle,
    /// Travelling up (doors closed).
    MovingUp,
    /// Travelling down (doors closed).
    MovingDown,
    /// Doors opening at a floor.
    DoorsOpening,
    /// Doors fully open: passengers get in and out.
    DoorsOpen,
    /// Doors closing (may reopen for a late passenger).
    DoorsClosing,
    /// Taken out of normal service: a fault, a rescue, or no power.
    OutOfService,
    /// Fire service: recalled to the recall floor and parked there.
    FireService,
}

impl CarState {
    /// Lower-case name used in JSON, logs and metric labels.
    pub fn name(self) -> &'static str {
        match self {
            CarState::Idle => "idle",
            CarState::MovingUp => "moving_up",
            CarState::MovingDown => "moving_down",
            CarState::DoorsOpening => "doors_opening",
            CarState::DoorsOpen => "doors_open",
            CarState::DoorsClosing => "doors_closing",
            CarState::OutOfService => "out_of_service",
            CarState::FireService => "fire_service",
        }
    }
    /// Every state, in a fixed order (for metrics).
    pub const ALL: [CarState; 8] = [
        CarState::Idle,
        CarState::MovingUp,
        CarState::MovingDown,
        CarState::DoorsOpening,
        CarState::DoorsOpen,
        CarState::DoorsClosing,
        CarState::OutOfService,
        CarState::FireService,
    ];
}

/// What can happen to a car.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Event {
    /// Start travelling.
    Depart(Dir),
    /// Stopped at the target.
    Arrived,
    /// Start opening the doors.
    OpenDoors,
    /// The doors are fully open.
    DoorsFullyOpen,
    /// Start closing the doors.
    CloseDoors,
    /// The doors are fully closed.
    DoorsFullyClosed,
    /// Reopen closing doors (a passenger in the way or a late arrival).
    Reopen,
    /// A fault (drive, sensor, power): leave normal service.
    Fault,
    /// Back in service after a repair.
    Repair,
    /// Fire alarm: recall to the recall floor.
    FireRecall,
    /// Fire alarm reset.
    FireReset,
}

/// Why the car refused an event or an action.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Refusal {
    /// It would move (or depart) while the doors are not fully closed.
    DoorsNotClosed,
    /// Someone would board or leave while the doors are not fully open.
    DoorsNotOpen,
    /// It would open the doors while moving.
    Moving,
    /// It would open the doors away from a floor level.
    NotLevel,
    /// One more person would exceed the rated number of people.
    OverCapacityPeople,
    /// The passenger's weight would exceed the rated load.
    OverCapacityKg,
    /// The event is not allowed in this state.
    InvalidTransition(CarState, Event),
}

/// A fault in progress.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FaultKind {
    /// The drive tripped (motor, brake or safety circuit).
    Drive,
    /// The position sensor disagrees with the floor sensors.
    Sensor,
    /// Mains power lost.
    Power,
}

impl FaultKind {
    /// Lower-case name.
    pub fn name(self) -> &'static str {
        match self {
            FaultKind::Drive => "drive",
            FaultKind::Sensor => "sensor",
            FaultKind::Power => "power",
        }
    }
}

/// One car.
#[derive(Debug, Clone)]
pub struct Car {
    /// Index in the group (0-based); shown as a letter (A, B, ...).
    pub id: usize,
    /// Current state.
    pub state: CarState,
    /// True position of the car floor, metres above the lobby.
    pub pos_m: f64,
    /// Signed velocity, m/s (up positive).
    pub vel: f64,
    /// Door opening: 0 closed, 1 fully open.
    pub door: f64,
    /// Direction the car last travelled or will travel next.
    pub heading: Dir,
    /// Direction lantern while stopped with doors open (who may board).
    pub lantern: Option<Dir>,
    /// Floor the car is driving to.
    pub target: Option<Floor>,
    /// Whether the doors open on arrival at `target`.
    pub target_opens: bool,
    /// Passenger ids inside.
    pub riders: Vec<usize>,
    /// Weight of the passengers inside, kg.
    pub load_kg: f64,
    /// Destinations pressed inside the car (or sent as car calls).
    pub car_calls: u64,
    /// Hall calls assigned to this car, per direction.
    pub pickups: [u64; 2],
    /// Destination-dispatch pick-ups assigned to this car, per direction.
    pub dd_pickups: [u64; 2],
    /// Destination-dispatch passengers assigned to this car and still waiting.
    pub dd_assigned: Vec<usize>,
    /// Where to park when idle (no doors open on arrival).
    pub park_target: Option<Floor>,
    /// Floors this car serves (zoning).
    pub zone: u64,
    /// When the doors last became fully open.
    pub open_since: f64,
    /// Busy with a passenger transfer until this time.
    pub transfer_until: f64,
    /// Passengers moved (in or out) at this stop.
    pub moved_here: u32,
    /// Reopens at this stop.
    pub reopens: u32,
    /// Whether a passenger was refused for lack of room at this stop.
    pub full_here: bool,
    /// Full door cycles (open and close).
    pub door_cycles: u64,
    /// Trips started.
    pub starts: u64,
    /// Metres travelled.
    pub odometer_m: f64,
    /// Energy drawn from the grid by the drive, J.
    pub energy_drawn_j: f64,
    /// Energy a regenerative drive returns, J.
    pub energy_regen_j: f64,
    /// Standby energy (lights, fan, controls), J.
    pub energy_standby_j: f64,
    /// Since when the car has been idle.
    pub idle_since: f64,
    /// Highest fencing token accepted from a controller.
    pub fence: u64,
    /// Fault in progress.
    pub fault: Option<FaultKind>,
    /// Encoder error, metres (what the encoder reads minus the truth).
    pub encoder_bias_m: f64,
    /// Encoder drift per metre travelled once the sensor fault starts.
    pub encoder_drift_per_m: f64,
    /// Rescue or recall destination while out of normal service.
    pub special_target: Option<Floor>,
    /// Doors opened while not level (with the plausibility check off).
    pub mislevel_openings: u32,
    /// Largest such offset, metres.
    pub mislevel_max_m: f64,
}

impl Car {
    /// A car parked at `floor`, idle, serving the floors in `zone`.
    pub fn new(id: usize, floor: Floor, floor_h: f64, zone: u64) -> Car {
        Car {
            id,
            state: CarState::Idle,
            pos_m: floor as f64 * floor_h,
            vel: 0.0,
            door: 0.0,
            heading: Dir::Up,
            lantern: None,
            target: None,
            target_opens: false,
            riders: Vec::new(),
            load_kg: 0.0,
            car_calls: 0,
            pickups: [0, 0],
            dd_pickups: [0, 0],
            dd_assigned: Vec::new(),
            park_target: None,
            zone,
            open_since: 0.0,
            transfer_until: 0.0,
            moved_here: 0,
            reopens: 0,
            full_here: false,
            door_cycles: 0,
            starts: 0,
            odometer_m: 0.0,
            energy_drawn_j: 0.0,
            energy_regen_j: 0.0,
            energy_standby_j: 0.0,
            idle_since: 0.0,
            fence: 0,
            fault: None,
            encoder_bias_m: 0.0,
            encoder_drift_per_m: 0.0,
            special_target: None,
            mislevel_openings: 0,
            mislevel_max_m: 0.0,
        }
    }

    /// The car's name: A, B, C, ...
    pub fn name(&self) -> String {
        car_name(self.id)
    }

    /// The position the car believes (true position plus encoder error).
    pub fn measured_m(&self) -> f64 {
        self.pos_m + self.encoder_bias_m
    }

    /// The nearest floor to the measured position.
    pub fn floor(&self, floor_h: f64) -> Floor {
        (self.measured_m() / floor_h).round().max(0.0) as Floor
    }

    /// Whether the car believes it is level with a floor (within 5 mm).
    pub fn level(&self, floor_h: f64) -> bool {
        let f = self.floor(floor_h) as f64 * floor_h;
        (self.measured_m() - f).abs() < 0.005
    }

    /// The car's direction of motion, if moving.
    pub fn moving(&self) -> Option<Dir> {
        match self.state {
            CarState::MovingUp => Some(Dir::Up),
            CarState::MovingDown => Some(Dir::Down),
            _ => None,
        }
    }

    /// The nearest floor at which the car can still stop, going the way it
    /// moves (its current floor when stopped).
    pub fn next_stoppable(&self, spec: &CarSpec, floor_h: f64, floors: Floor) -> Floor {
        if self.vel == 0.0 {
            return self.floor(floor_h);
        }
        // One control step (0.1 s) of slack: the profile is integrated in
        // steps, so a stop the car was already braking for may sit a few
        // centimetres inside the exact stopping distance.
        let slack = self.vel.abs() * 0.1;
        let ahead = self.measured_m()
            + self.vel.signum()
                * (physics::stopping_distance(self.vel.abs(), spec.accel_mps2) - slack - 1e-6);
        let f = ahead / floor_h;
        let f = if self.vel > 0.0 { f.ceil() } else { f.floor() };
        f.clamp(0.0, (floors - 1) as f64) as Floor
    }

    /// In normal service (not out of service, not on fire service).
    pub fn in_service(&self) -> bool {
        !matches!(self.state, CarState::OutOfService | CarState::FireService)
    }

    /// People inside.
    pub fn people(&self) -> u32 {
        self.riders.len() as u32
    }

    /// Every stop the car has (car calls and pick-ups of both kinds).
    pub fn all_stops(&self) -> u64 {
        self.car_calls | self.pickups[0] | self.pickups[1] | self.dd_pickups[0] | self.dd_pickups[1]
    }

    /// The single place where the state changes. Refuses events that are
    /// not allowed in the current state or would break a safety rule.
    pub fn apply(&mut self, ev: Event, floor_h: f64) -> Result<CarState, Refusal> {
        use CarState::*;
        let from = self.state;
        let next = match (from, ev) {
            (Idle | DoorsClosing, Event::Depart(d)) => {
                if self.door > 0.0 {
                    return Err(Refusal::DoorsNotClosed);
                }
                self.heading = d;
                self.lantern = None;
                self.starts += 1;
                if d == Dir::Up {
                    MovingUp
                } else {
                    MovingDown
                }
            }
            (MovingUp | MovingDown, Event::Arrived) => {
                if self.vel != 0.0 {
                    return Err(Refusal::Moving);
                }
                self.full_here = false; // another floor, another chance
                Idle
            }
            (Idle | DoorsClosing, Event::OpenDoors) | (DoorsClosing, Event::Reopen) => {
                if self.vel != 0.0 {
                    return Err(Refusal::Moving);
                }
                if !self.level(floor_h) {
                    return Err(Refusal::NotLevel);
                }
                if from == DoorsClosing {
                    self.reopens += 1;
                } else {
                    self.reopens = 0;
                    self.moved_here = 0;
                    self.full_here = false;
                }
                DoorsOpening
            }
            (DoorsOpening, Event::DoorsFullyOpen) => DoorsOpen,
            (DoorsOpen | DoorsOpening, Event::CloseDoors) => DoorsClosing,
            (DoorsClosing, Event::DoorsFullyClosed) => {
                if self.door > 0.0 {
                    return Err(Refusal::DoorsNotClosed);
                }
                self.door_cycles += 1;
                Idle
            }
            (_, Event::Fault) => OutOfService,
            (OutOfService, Event::Repair) => {
                if self.vel != 0.0 {
                    return Err(Refusal::Moving);
                }
                if self.door > 0.0 {
                    return Err(Refusal::DoorsNotClosed);
                }
                self.fault = None;
                self.special_target = None;
                Idle
            }
            // A broken car stays out of service (its rescue goes on). A car
            // that only lacks mains power joins the recall: the generator
            // can move it.
            (OutOfService, Event::FireRecall) if self.fault != Some(FaultKind::Power) => {
                OutOfService
            }
            (OutOfService, Event::FireRecall) => {
                self.fault = None;
                FireService
            }
            (_, Event::FireRecall) => FireService,
            (FireService, Event::FireReset) => {
                if self.vel != 0.0 {
                    return Err(Refusal::Moving);
                }
                if self.door > 0.0 {
                    return Err(Refusal::DoorsNotClosed);
                }
                self.special_target = None;
                Idle
            }
            (s, e) => return Err(Refusal::InvalidTransition(s, e)),
        };
        self.state = next;
        Ok(next)
    }

    /// Board a passenger of `mass_kg`. Refuses when the doors are not open
    /// or the car has no room or weight left for them.
    pub fn board(&mut self, pid: usize, mass_kg: f64, spec: &CarSpec) -> Result<(), Refusal> {
        if self.door < 1.0 {
            return Err(Refusal::DoorsNotOpen);
        }
        if self.people() + 1 > spec.capacity_people {
            return Err(Refusal::OverCapacityPeople);
        }
        if self.load_kg + mass_kg > spec.capacity_kg + 1e-9 {
            return Err(Refusal::OverCapacityKg);
        }
        self.riders.push(pid);
        self.load_kg += mass_kg;
        Ok(())
    }

    /// Let passenger `pid` of `mass_kg` out.
    pub fn alight(&mut self, pid: usize, mass_kg: f64) {
        if let Some(i) = self.riders.iter().position(|&p| p == pid) {
            self.riders.remove(i);
            self.load_kg = (self.load_kg - mass_kg).max(0.0);
            if self.riders.is_empty() {
                self.load_kg = 0.0;
            }
        }
    }

    /// One step of `dt` toward `target_m` (measured position) at most
    /// `vmax`. Refuses to move a car whose doors are not closed. Returns
    /// whether it arrived. Accounts energy, distance and encoder drift.
    pub fn drive(
        &mut self,
        target_m: f64,
        vmax: f64,
        spec: &CarSpec,
        dt: f64,
    ) -> Result<bool, Refusal> {
        if self.door > 0.0 {
            return Err(Refusal::DoorsNotClosed);
        }
        let measured = self.measured_m();
        let (m, v, arrived) =
            physics::step_toward(measured, self.vel, target_m, vmax, spec.accel_mps2, dt);
        self.move_to(self.pos_m + (m - measured), v, spec, dt);
        Ok(arrived)
    }

    /// One step of an emergency stop. Returns whether the car is stopped.
    pub fn brake(&mut self, spec: &CarSpec, dt: f64) -> bool {
        if self.vel == 0.0 {
            return true;
        }
        let (p, v) = physics::step_brake(self.pos_m, self.vel, spec.emergency_decel_mps2, dt);
        self.move_to(p, v, spec, dt);
        self.vel == 0.0
    }

    fn move_to(&mut self, new_pos: f64, new_vel: f64, spec: &CarSpec, dt: f64) {
        let dx = new_pos - self.pos_m;
        let accel = (new_vel - self.vel) / dt;
        let avg_v = dx / dt;
        let mass = spec.car_mass_kg + self.load_kg;
        let joules = physics::mechanical_power_w(spec, mass, avg_v, accel) * dt;
        let (drawn, back) = physics::energy_split(spec, joules);
        self.energy_drawn_j += drawn;
        self.energy_regen_j += back;
        self.odometer_m += dx.abs();
        self.encoder_bias_m += self.encoder_drift_per_m * dx.abs();
        self.pos_m = new_pos;
        self.vel = new_vel;
    }

    /// Doors one step toward open (`opening`) or closed. Refuses to open a
    /// moving car. Returns the new opening (0 to 1).
    pub fn move_doors(&mut self, opening: bool, spec: &CarSpec, dt: f64) -> Result<f64, Refusal> {
        if opening {
            if self.vel != 0.0 {
                return Err(Refusal::Moving);
            }
            self.door = (self.door + dt / spec.door_open_s).min(1.0);
        } else {
            self.door = (self.door - dt / spec.door_close_s).max(0.0);
        }
        // Snap tiny floating-point remainders.
        if self.door > 1.0 - 1e-9 {
            self.door = 1.0;
        }
        if self.door < 1e-9 {
            self.door = 0.0;
        }
        Ok(self.door)
    }

    /// Accept a command stamped with a controller's fencing token. A car
    /// remembers the highest token it has seen and refuses anything older:
    /// a controller that was replaced (its lease ran out and a standby took
    /// over with a higher token) can no longer steer it.
    pub fn accept_token(&mut self, token: u64, fencing: bool) -> bool {
        if fencing && token < self.fence {
            return false;
        }
        self.fence = self.fence.max(token);
        true
    }

    /// Every safety rule broken right now, judged from the true position.
    /// `floors` is the number of floors, `fire_floor` the floor on fire
    /// (doors must never open there during a fire recall).
    pub fn check_invariants(
        &self,
        spec: &CarSpec,
        floor_h: f64,
        floors: Floor,
        fire_floor: Option<Floor>,
    ) -> Vec<&'static str> {
        let mut v = Vec::new();
        if self.vel != 0.0 && self.door > 0.0 {
            v.push("moving with doors open");
        }
        if matches!(self.state, CarState::MovingUp | CarState::MovingDown) && self.door > 0.0 {
            v.push("moving state with doors open");
        }
        if self.door > 0.0 {
            let f = (self.pos_m / floor_h).round();
            if (self.pos_m - f * floor_h).abs() > MAX_OFF_LEVEL_M {
                v.push("doors open away from floor level");
            }
            if let Some(ff) = fire_floor {
                if f as Floor == ff {
                    v.push("doors open on the fire floor");
                }
            }
        }
        if self.people() > spec.capacity_people {
            v.push("more people than rated");
        }
        if self.load_kg > spec.capacity_kg + 1e-6 {
            v.push("heavier than rated load");
        }
        let top = (floors - 1) as f64 * floor_h;
        if self.pos_m < -0.05 || self.pos_m > top + 0.05 {
            v.push("outside the shaft");
        }
        if self.vel.abs() > spec.rated_speed_mps + 1e-9 {
            v.push("over rated speed");
        }
        if self.state == CarState::DoorsOpen && self.door < 1.0 {
            v.push("doors-open state with doors not open");
        }
        v
    }
}

/// A car's letter: 0 is A, 1 is B, and after Z, AA, AB, ...
pub fn car_name(id: usize) -> String {
    let letters = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    if id < 26 {
        (letters[id] as char).to_string()
    } else {
        format!(
            "{}{}",
            letters[id / 26 - 1] as char,
            letters[id % 26] as char
        )
    }
}

/// Parse a car letter (A, b, AA) or number back to an index.
pub fn parse_car(s: &str) -> Option<usize> {
    if let Ok(n) = s.parse::<usize>() {
        return Some(n);
    }
    let up = s.to_ascii_uppercase();
    let b = up.as_bytes();
    match b.len() {
        1 if b[0].is_ascii_uppercase() => Some((b[0] - b'A') as usize),
        2 if b[0].is_ascii_uppercase() && b[1].is_ascii_uppercase() => {
            Some((b[0] - b'A' + 1) as usize * 26 + (b[1] - b'A') as usize)
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const H: f64 = 3.6;

    fn car() -> Car {
        Car::new(0, 0, H, u64::MAX)
    }

    #[test]
    fn a_full_stop_cycle_follows_the_graph() {
        let s = CarSpec::default();
        let mut c = car();
        assert_eq!(c.apply(Event::OpenDoors, H), Ok(CarState::DoorsOpening));
        while c.move_doors(true, &s, 0.1).unwrap() < 1.0 {}
        assert_eq!(c.apply(Event::DoorsFullyOpen, H), Ok(CarState::DoorsOpen));
        assert_eq!(c.apply(Event::CloseDoors, H), Ok(CarState::DoorsClosing));
        // Cannot depart before the doors are closed.
        assert_eq!(
            c.apply(Event::Depart(Dir::Up), H),
            Err(Refusal::DoorsNotClosed)
        );
        while c.move_doors(false, &s, 0.1).unwrap() > 0.0 {}
        assert_eq!(c.apply(Event::DoorsFullyClosed, H), Ok(CarState::Idle));
        assert_eq!(c.door_cycles, 1);
        assert_eq!(c.apply(Event::Depart(Dir::Up), H), Ok(CarState::MovingUp));
        let mut arrived = false;
        while !arrived {
            arrived = c.drive(3.0 * H, s.rated_speed_mps, &s, 0.1).unwrap();
            assert!(c.check_invariants(&s, H, 40, None).is_empty());
        }
        assert_eq!(c.apply(Event::Arrived, H), Ok(CarState::Idle));
        assert_eq!(c.floor(H), 3);
        assert!(c.energy_drawn_j + c.energy_regen_j > 0.0);
    }

    #[test]
    fn unsafe_events_are_refused() {
        let s = CarSpec::default();
        let mut c = car();
        // Doors cannot open between floors.
        c.pos_m = 1.0;
        assert_eq!(c.apply(Event::OpenDoors, H), Err(Refusal::NotLevel));
        // Doors cannot open while moving.
        c.pos_m = 0.0;
        c.apply(Event::Depart(Dir::Up), H).unwrap();
        c.drive(10.0 * H, 5.0, &s, 0.1).unwrap();
        assert_eq!(c.move_doors(true, &s, 0.1), Err(Refusal::Moving));
        assert!(matches!(
            c.apply(Event::OpenDoors, H),
            Err(Refusal::InvalidTransition(
                CarState::MovingUp,
                Event::OpenDoors
            ))
        ));
        // A car with open doors cannot be driven.
        let mut d = car();
        d.apply(Event::OpenDoors, H).unwrap();
        d.move_doors(true, &s, 0.1).unwrap();
        assert_eq!(d.drive(H, 5.0, &s, 0.1), Err(Refusal::DoorsNotClosed));
        // Repair only from out of service.
        assert!(matches!(
            d.apply(Event::Repair, H),
            Err(Refusal::InvalidTransition(..))
        ));
    }

    #[test]
    fn boarding_respects_people_and_weight() {
        let s = CarSpec::default();
        let mut c = car();
        assert_eq!(c.board(1, 70.0, &s), Err(Refusal::DoorsNotOpen));
        c.door = 1.0;
        for p in 0..21 {
            c.board(p, 70.0, &s).unwrap();
        }
        assert_eq!(c.board(99, 70.0, &s), Err(Refusal::OverCapacityPeople));
        c.alight(0, 70.0);
        // 20 x 70 = 1400 kg; a 250 kg cart does not fit.
        assert_eq!(c.board(100, 250.0, &s), Err(Refusal::OverCapacityKg));
        c.board(101, 200.0, &s).unwrap();
        assert!(c.check_invariants(&s, H, 40, None).is_empty());
    }

    #[test]
    fn faults_fire_and_fencing() {
        let s = CarSpec::default();
        let mut c = car();
        c.apply(Event::Depart(Dir::Up), H).unwrap();
        c.drive(20.0 * H, 5.0, &s, 0.1).unwrap();
        assert_eq!(c.apply(Event::Fault, H), Ok(CarState::OutOfService));
        assert_eq!(c.apply(Event::Repair, H), Err(Refusal::Moving));
        while !c.brake(&s, 0.1) {}
        assert_eq!(c.apply(Event::Repair, H), Ok(CarState::Idle));
        assert_eq!(c.apply(Event::FireRecall, H), Ok(CarState::FireService));
        assert_eq!(c.apply(Event::FireReset, H), Ok(CarState::Idle));
        assert!(c.accept_token(2, true));
        assert!(
            !c.accept_token(1, true),
            "an older controller is fenced off"
        );
        assert!(c.accept_token(1, false), "without fencing anything goes");
        assert_eq!(c.fence, 2);
    }

    #[test]
    fn invariants_catch_an_off_level_opening_and_the_fire_floor() {
        let s = CarSpec::default();
        let mut c = car();
        c.pos_m = 5.0 * H + 0.08;
        c.door = 0.5;
        assert_eq!(
            c.check_invariants(&s, H, 40, None),
            vec!["doors open away from floor level"]
        );
        c.pos_m = 5.0 * H;
        assert_eq!(
            c.check_invariants(&s, H, 40, Some(5)),
            vec!["doors open on the fire floor"]
        );
    }

    #[test]
    fn stoppable_floor_and_names() {
        let s = CarSpec::default();
        let mut c = car();
        c.pos_m = 10.0 * H;
        c.vel = 5.0; // 12.5 m to stop, less 0.5 m slack: 3.33 floors
        assert_eq!(c.next_stoppable(&s, H, 40), 14);
        c.vel = -5.0;
        assert_eq!(c.next_stoppable(&s, H, 40), 6);
        c.vel = 1.0; // 0.5 m less 0.1 m: still this floor's next one up
        assert_eq!(c.next_stoppable(&s, H, 40), 11);
        assert_eq!(
            (car_name(0), car_name(7), car_name(27)),
            ("A".into(), "H".into(), "AB".into())
        );
        assert_eq!(
            (
                parse_car("c"),
                parse_car("AB"),
                parse_car("3"),
                parse_car("?")
            ),
            (Some(2), Some(27), Some(3), None)
        );
    }
}
