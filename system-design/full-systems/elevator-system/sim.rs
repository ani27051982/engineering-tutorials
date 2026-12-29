//! The building: a group of cars, passengers and a dispatcher, stepped on
//! a virtual clock.
//!
//! Every step (100 ms of virtual time by default) the simulation:
//!
//! 1. lets passengers arrive: a passenger with a hall button presses up or
//!    down (one hall call per floor, direction and bank); with destination
//!    dispatch they key in their floor and wait for a car letter;
//! 2. if a controller holds the lease (see [`crate::election`]), asks the
//!    [`Dispatcher`] to place every unassigned call, and gives idle cars
//!    work when the dispatcher pulls instead of pushes. Each assignment is
//!    a command stamped with the controller's fencing token, which the car
//!    checks ([`Car::accept_token`]);
//! 3. moves every car one step through its state machine: pick the next
//!    stop the way a collective (LOOK) car does, drive, open the doors,
//!    let people out then in (one person per second, never over the rated
//!    load), close (reopening at most twice for a late passenger);
//! 4. sends idle cars to park where demand is expected;
//! 5. checks every car's safety invariants from the true position and
//!    counts any violation.
//!
//! The building modes are here too: a car that breaks down mid-trip
//! (stop, automatic rescue to the nearest floor, its calls given to other
//! cars), an encoder that drifts (caught by a plausibility check against
//! the floor sensors, or not), loss of mains power (cars brought down one
//! at a time on the generator), and fire recall.
//!
//! When nothing is happening (no passengers, all cars parked) the clock
//! jumps to the next arrival, so a whole day takes a second or two.
//!
//! Author: Animesh Kumar Dubey

use crate::car::{bit, Car, CarState, Dir, Event, FaultKind, Floor, Refusal, DOOR_ZONE_M};
use crate::dispatch::{
    ahead_mask, farthest, nearest, Call, CarView, Dispatcher, GroupView, Timing,
};
use crate::physics::{self, CarSpec};
use crate::traffic::Trip;

/// Where idle cars wait.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Parking {
    /// Stay where they stopped.
    None,
    /// Go back to the lobby (at most half the cars there).
    Lobby,
    /// Go to the floors with the most recent arrivals, one car per floor.
    Predicted,
}

/// Building and policy settings.
#[derive(Debug, Clone)]
pub struct SimConfig {
    /// Floors, the lobby (0) included.
    pub floors: Floor,
    /// Floor-to-floor height, m.
    pub floor_h: f64,
    /// Cars in the group.
    pub cars: usize,
    /// The car model.
    pub spec: CarSpec,
    /// Step, s of virtual time.
    pub dt: f64,
    /// Floors served by each bank (one entry without zoning).
    pub zones: Vec<u64>,
    /// Bank of each car.
    pub car_bank: Vec<usize>,
    /// Where idle cars wait.
    pub parking: Parking,
    /// Idle time before a car parks, s.
    pub park_after_s: f64,
    /// Cars refuse commands with an older fencing token.
    pub fencing: bool,
    /// Compare the encoder with the floor sensors at every floor passed.
    pub sensor_check: bool,
    /// On generator power, bring cars down one at a time.
    pub sequential_power_return: bool,
    /// Generator capacity, kW.
    pub generator_kw: f64,
    /// Peak draw of one car starting a run, kW.
    pub car_peak_kw: f64,
    /// Time for the generator to start, s.
    pub generator_start_s: f64,
    /// Time for a tripped generator to restart, s.
    pub generator_restart_s: f64,
    /// Recall floor when the fire is on the lobby.
    pub fire_alternate_floor: Floor,
    /// A car with at least this share of its rated people skips hall
    /// calls (load bypass).
    pub bypass_share: f64,
    /// A wait over this is a long wait, s.
    pub long_wait_s: f64,
    /// Where each car starts.
    pub start_floors: Vec<Floor>,
}

impl Default for SimConfig {
    /// 40 floors (lobby and 39 above) of 3.6 m, 8 cars of 21 persons at
    /// 5 m/s, one bank, no parking, fencing and sensor checks on.
    fn default() -> Self {
        let cars = 8;
        SimConfig {
            floors: 40,
            floor_h: 3.6,
            cars,
            spec: CarSpec::default(),
            dt: 0.1,
            zones: vec![all_floors(40)],
            car_bank: vec![0; cars],
            parking: Parking::None,
            park_after_s: 15.0,
            fencing: true,
            sensor_check: true,
            sequential_power_return: true,
            generator_kw: 50.0,
            car_peak_kw: 38.0,
            generator_start_s: 10.0,
            generator_restart_s: 30.0,
            fire_alternate_floor: 2,
            bypass_share: 0.8,
            long_wait_s: 60.0,
            start_floors: vec![0; cars],
        }
    }
}

impl SimConfig {
    /// Split the cars into a low-rise bank (lobby to the middle floor)
    /// and a high-rise bank (lobby plus the floors above), half each.
    pub fn zoned(mut self) -> Self {
        let mid = self.floors / 2; // floors 1..mid-1 low, mid.. high
        let low = all_floors(mid);
        let high = 1 | (all_floors(self.floors) & !all_floors(mid));
        self.zones = vec![low, high];
        let half = self.cars / 2;
        self.car_bank = (0..self.cars).map(|i| usize::from(i >= half)).collect();
        self
    }

    /// Timings for the dispatchers' estimates.
    pub fn timing(&self) -> Timing {
        let s = &self.spec;
        Timing {
            floor_h: self.floor_h,
            vmax: s.rated_speed_mps,
            accel: s.accel_mps2,
            stop_s: s.door_open_s + s.min_dwell_s + s.door_close_s,
            transfer_s: s.transfer_s,
        }
    }
}

/// Floors `0..n` as a mask.
pub fn all_floors(n: Floor) -> u64 {
    if n >= 64 {
        u64::MAX
    } else {
        (1u64 << n) - 1
    }
}

/// Where a passenger is.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PaxState {
    /// Waiting at a floor.
    Waiting,
    /// In a car.
    Riding,
    /// At their destination.
    Delivered,
    /// Sent to the stairs (fire) or let out at the recall floor.
    Evacuated,
}

impl PaxState {
    /// Lower-case name.
    pub fn name(self) -> &'static str {
        match self {
            PaxState::Waiting => "waiting",
            PaxState::Riding => "riding",
            PaxState::Delivered => "delivered",
            PaxState::Evacuated => "evacuated",
        }
    }
}

/// One passenger.
#[derive(Debug, Clone)]
pub struct Pax {
    /// Index.
    pub id: usize,
    /// Origin of the current leg.
    pub from: Floor,
    /// Destination of the current leg (the lobby on the first leg of a
    /// trip between two zones).
    pub to: Floor,
    /// Final destination.
    pub final_to: Floor,
    /// Body mass, kg.
    pub mass_kg: f64,
    /// First arrival at the hall.
    pub arrive_s: f64,
    /// Start of the current wait.
    pub leg_since: f64,
    /// Total time spent waiting so far.
    pub wait_s: f64,
    /// First boarding.
    pub board_s: Option<f64>,
    /// Arrival at the final destination.
    pub done_s: Option<f64>,
    /// Where they are.
    pub state: PaxState,
    /// Car assigned (destination dispatch) or ridden.
    pub car: Option<usize>,
    /// Keyed in a destination (destination dispatch) rather than up/down.
    pub dd: bool,
    /// Bank of the current leg.
    pub bank: usize,
    /// Times their assigned car changed (destination dispatch).
    pub reassigned: u32,
    /// Tick before which an unplaced destination request is not tried
    /// again (no car had room; the group retries once a second).
    pub retry_tick: u64,
}

impl Pax {
    /// Direction of the current leg.
    pub fn dir(&self) -> Dir {
        Dir::between(self.from, self.to).unwrap_or(Dir::Up)
    }
}

/// A hall call (one per bank, floor and direction).
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct HallCall {
    /// Registered and not yet answered.
    pub on: bool,
    /// When it was registered.
    pub since: f64,
    /// Car it is assigned to.
    pub car: Option<usize>,
}

/// The building's mode.
#[derive(Debug, Clone, PartialEq)]
pub enum Mode {
    /// Normal service.
    Normal,
    /// Fire recall (phase I): every car to the recall floor, doors open.
    Fire {
        /// Floor where the alarm went off.
        fire_floor: Floor,
        /// Floor the cars return to.
        recall_floor: Floor,
        /// When the alarm went off.
        since: f64,
        /// When the last car was parked at the recall floor.
        all_recalled_at: Option<f64>,
        /// The alarm was reset: every car finishes its recall (so that
        /// nobody stays locked in between two floors), closes its doors
        /// and resumes.
        resetting: bool,
    },
    /// Mains power lost: cars come down one at a time on the generator,
    /// then one car stays in service.
    Power {
        /// When the mains failed.
        since: f64,
        /// When the generator can take load.
        gen_ready_at: f64,
        /// Cars still to bring down, in order.
        queue: Vec<usize>,
        /// Cars being brought down now.
        returning: Vec<usize>,
        /// Cars that are down.
        returned: Vec<usize>,
        /// When the last car came down.
        all_returned_at: Option<f64>,
        /// The car kept in service on the generator.
        service_car: Option<usize>,
    },
}

/// Rescue progress of a car out of service.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Rescue {
    /// Nothing to do.
    None,
    /// Braking to a stop.
    Stopping,
    /// Moving at inspection speed to the nearest floor.
    Levelling(Floor),
    /// Opening the doors to let people out.
    Releasing,
    /// Closing the doors, then parked.
    Closing,
    /// Parked with doors closed, waiting for repair.
    Parked,
}

/// One line of a car trace (for the worked examples).
#[derive(Debug, Clone, PartialEq)]
pub struct TraceRow {
    /// Virtual time, s.
    pub t: f64,
    /// State entered.
    pub state: CarState,
    /// Position, m.
    pub pos_m: f64,
    /// Velocity, m/s.
    pub vel: f64,
    /// People inside.
    pub people: u32,
}

/// Counters the simulation keeps.
#[derive(Debug, Clone, Default)]
pub struct Stats {
    /// Passengers created.
    pub spawned: u64,
    /// Passengers at their final destination.
    pub delivered: u64,
    /// Total wait of each delivered passenger.
    pub waits: Vec<f64>,
    /// Arrival to destination of each delivered passenger.
    pub journeys: Vec<f64>,
    /// Deliveries in each 5-minute window.
    pub delivered_by_5min: Vec<u32>,
    /// Delivered passengers who waited more than `long_wait_s`.
    pub long_waits: u64,
    /// Stops with doors opened.
    pub stops: u64,
    /// Stops where nobody got in or out.
    pub wasted_stops: u64,
    /// Hall calls registered.
    pub hall_calls: u64,
    /// Hall calls answered.
    pub hall_calls_served: u64,
    /// Calls given to another car because their car broke down.
    pub reassigned_breakdown: u64,
    /// Hall calls handed to another car by a loaded car (load bypass).
    pub reassigned_bypass: u64,
    /// Hall calls registered again because the car that came was full.
    pub reregistered_full: u64,
    /// Destination-dispatch passengers told a new car.
    pub reannounced: u64,
    /// Commands refused by the fencing check.
    pub fenced_rejected: u64,
    /// Commands from a deposed controller that cars accepted (only
    /// without fencing).
    pub stale_accepted: u64,
    /// Safety invariant violations.
    pub violations: u64,
    /// The first few violations, for reports.
    pub first_violations: Vec<String>,
    /// A passenger delivered twice (must stay 0).
    pub duplicate_deliveries: u64,
    /// Generator overloads.
    pub generator_trips: u64,
    /// Parking moves started.
    pub parking_moves: u64,
    /// Passengers who changed cars at the lobby (zoning).
    pub transfers: u64,
    /// Encoder faults caught by the plausibility check.
    pub sensor_faults_detected: u64,
    /// Passengers sent to the stairs by a fire recall.
    pub evacuated: u64,
    /// Passengers let out of a car at a recall or rescue floor.
    pub released: u64,
    /// Hall calls a deposed controller assigned to a second car.
    pub double_assigned: u64,
}

/// The simulation.
pub struct Sim {
    /// Settings.
    pub cfg: SimConfig,
    /// Step counter (time is `tick * dt`).
    pub tick: u64,
    /// The cars.
    pub cars: Vec<Car>,
    dispatcher: Box<dyn Dispatcher>,
    /// Every passenger so far (except those forgotten, see
    /// [`Sim::forget_pax`]).
    pub pax: Vec<Pax>,
    free_pax: Vec<usize>,
    trips: Vec<Trip>,
    next_trip: usize,
    waiting: Vec<[Vec<usize>; 2]>,
    /// Hall calls: `[bank][floor][dir]`.
    pub hall: Vec<Vec<[HallCall; 2]>>,
    dd_unassigned: Vec<usize>,
    /// Fencing token of the controller holding the lease (`None`: no
    /// controller, nothing is dispatched).
    pub leader_token: Option<u64>,
    /// Building mode.
    pub mode: Mode,
    rescue: Vec<Rescue>,
    door_prev: Vec<f64>,
    demand: Vec<Vec<u32>>,
    demand_slot: u64,
    gen_down_until: f64,
    /// `Some` while mains power is out: when the generator can take load.
    /// Kept beside the mode, because a fire can happen during an outage.
    generator_ready_at: Option<f64>,
    /// The one car that may drive on the generator during a fire recall.
    recall_turn: Option<usize>,
    active: usize,
    auto_repair: Vec<bool>,
    /// Counters.
    pub stats: Stats,
    /// Car to trace, and its trace.
    pub trace_car: Option<usize>,
    /// State changes of the traced car.
    pub trace: Vec<TraceRow>,
}

/// Distance of the terminal switches from the lowest and the highest floor, m.
const TERMINAL_M: f64 = 1.0;
const DEMAND_SLOTS: usize = 10;
const DEMAND_SLOT_S: f64 = 30.0;

impl Sim {
    /// A building with `cfg`, the dispatcher `d`, and the passengers
    /// `trips` (sorted by arrival time). A controller with token 1 holds
    /// the lease.
    pub fn new(cfg: SimConfig, d: Box<dyn Dispatcher>, mut trips: Vec<Trip>) -> Sim {
        trips.sort_by(|a, b| a.at_s.total_cmp(&b.at_s));
        let cars = (0..cfg.cars)
            .map(|i| {
                let bank = cfg.car_bank[i];
                Car::new(i, cfg.start_floors[i], cfg.floor_h, cfg.zones[bank])
            })
            .collect();
        let n = cfg.floors as usize;
        let banks = cfg.zones.len();
        Sim {
            tick: 0,
            hall: vec![vec![[HallCall::default(); 2]; n]; banks],
            waiting: vec![[Vec::new(), Vec::new()]; n],
            rescue: vec![Rescue::None; cfg.cars],
            door_prev: vec![0.0; cfg.cars],
            demand: vec![vec![0; n]; DEMAND_SLOTS],
            cars,
            dispatcher: d,
            pax: Vec::new(),
            free_pax: Vec::new(),
            trips,
            next_trip: 0,
            dd_unassigned: Vec::new(),
            leader_token: Some(1),
            mode: Mode::Normal,
            demand_slot: 0,
            gen_down_until: 0.0,
            generator_ready_at: None,
            recall_turn: None,
            active: 0,
            auto_repair: vec![false; cfg.cars],
            stats: Stats::default(),
            trace_car: None,
            trace: Vec::new(),
            cfg,
        }
    }

    /// Virtual time, s.
    pub fn now(&self) -> f64 {
        self.tick as f64 * self.cfg.dt
    }

    /// The dispatcher's name.
    pub fn dispatcher_name(&self) -> String {
        self.dispatcher.name()
    }

    /// Whether passengers key in destinations.
    pub fn destination_entry(&self) -> bool {
        self.dispatcher.destination_entry()
    }

    /// Passengers waiting or riding.
    pub fn in_flight(&self) -> usize {
        self.active
    }

    /// Trips not yet arrived.
    pub fn trips_left(&self) -> usize {
        self.trips.len() - self.next_trip
    }

    // ------------------------------------------------------------------
    // Passengers and calls
    // ------------------------------------------------------------------

    fn bank_for(&self, from: Floor, to: Floor) -> Option<usize> {
        self.cfg
            .zones
            .iter()
            .position(|z| z & bit(from) != 0 && z & bit(to) != 0)
    }

    /// Forget a passenger who has arrived or taken the stairs; the next
    /// passenger gets their place (and their number). A service that runs
    /// for years calls this, an experiment keeps everyone.
    pub fn forget_pax(&mut self, pid: usize) {
        if matches!(
            self.pax[pid].state,
            PaxState::Delivered | PaxState::Evacuated
        ) {
            self.free_pax.push(pid);
        }
    }

    /// Where a trip goes first and which bank takes it: straight there, or
    /// between two zones first to the lobby, then on.
    fn first_leg(&self, from: Floor, to: Floor) -> (Floor, usize) {
        match self.bank_for(from, to) {
            Some(b) => (to, b),
            None => (0, self.bank_for(from, 0).unwrap_or(0)),
        }
    }

    /// A passenger arrives now at `from` for `to`; `dd` when they key in
    /// the destination. Returns their id.
    pub fn add_pax(&mut self, from: Floor, to: Floor, mass_kg: f64, dd: bool) -> usize {
        let now = self.now();
        let id = self.free_pax.pop().unwrap_or(self.pax.len());
        let (leg_to, bank) = self.first_leg(from, to);
        let p = Pax {
            id,
            from,
            to: leg_to,
            final_to: to,
            mass_kg,
            arrive_s: now,
            leg_since: now,
            wait_s: 0.0,
            board_s: None,
            done_s: None,
            state: PaxState::Waiting,
            car: None,
            dd,
            bank,
            reassigned: 0,
            retry_tick: 0,
        };
        match self.pax.get_mut(id) {
            Some(slot) => *slot = p,
            None => self.pax.push(p),
        }
        self.stats.spawned += 1;
        self.active += 1;
        let slot = self.demand_slot as usize % DEMAND_SLOTS;
        self.demand[slot][from as usize] += 1;
        self.enqueue(id);
        id
    }

    fn enqueue(&mut self, id: usize) {
        let (from, dir, dd, bank) = {
            let p = &self.pax[id];
            (p.from, p.dir(), p.dd, p.bank)
        };
        self.waiting[from as usize][dir.idx()].push(id);
        if dd {
            self.dd_unassigned.push(id);
            return;
        }
        // A car of this bank already here with the right lantern takes them.
        let here = self.cars.iter().any(|c| {
            self.cfg.car_bank[c.id] == bank
                && matches!(c.state, CarState::DoorsOpening | CarState::DoorsOpen)
                && c.lantern == Some(dir)
                && c.floor(self.cfg.floor_h) == from
        });
        if !here {
            self.press_hall_bank(bank, from, dir);
        }
    }

    /// Press a hall button (bank 0). Returns whether a new call was made
    /// (pressing a lit button again changes nothing).
    pub fn press_hall(&mut self, floor: Floor, dir: Dir) -> bool {
        self.press_hall_bank(0, floor, dir)
    }

    fn press_hall_bank(&mut self, bank: usize, floor: Floor, dir: Dir) -> bool {
        let now = self.now();
        let h = &mut self.hall[bank][floor as usize][dir.idx()];
        if h.on {
            return false;
        }
        *h = HallCall {
            on: true,
            since: now,
            car: None,
        };
        self.stats.hall_calls += 1;
        true
    }

    /// Press a button inside car `car`. Returns whether it was accepted
    /// (the car is in service and serves that floor). In a fire recall no
    /// car takes calls, and on the generator only the car kept in service.
    pub fn press_car_call(&mut self, car: usize, floor: Floor) -> bool {
        if !self.car_available(car) || self.cars[car].zone & bit(floor) == 0 {
            return false;
        }
        let c = &mut self.cars[car];
        c.car_calls |= bit(floor);
        c.park_target = None;
        true
    }

    fn spawn_due(&mut self) {
        let now = self.now();
        while self.next_trip < self.trips.len() && self.trips[self.next_trip].at_s <= now + 1e-9 {
            let t = self.trips[self.next_trip].clone();
            self.next_trip += 1;
            if !matches!(self.mode, Mode::Fire { .. }) {
                let dd = self.dispatcher.destination_entry();
                self.add_pax(t.from, t.to, t.mass_kg, dd);
            }
        }
    }

    // ------------------------------------------------------------------
    // Dispatch
    // ------------------------------------------------------------------

    fn car_available(&self, i: usize) -> bool {
        let c = &self.cars[i];
        if !c.in_service() {
            return false;
        }
        match &self.mode {
            Mode::Normal => true,
            Mode::Fire { .. } => false,
            Mode::Power { service_car, .. } => *service_car == Some(i),
        }
    }

    /// The dispatcher's view of every car.
    pub fn views(&self) -> Vec<CarView> {
        let h = self.cfg.floor_h;
        self.cars
            .iter()
            .map(|c| {
                let moving = c.moving();
                let heading = if moving.is_some() {
                    moving
                } else if c.all_stops() != 0 || c.lantern.is_some() {
                    Some(c.lantern.unwrap_or(c.heading))
                } else {
                    None
                };
                let mut drops = 0u64;
                let mut assigned = Vec::with_capacity(c.dd_assigned.len());
                for &p in &c.dd_assigned {
                    let p = &self.pax[p];
                    drops |= bit(p.to);
                    assigned.push((p.from, p.dir(), p.to));
                }
                // Room left, counting 75 kg a person (load weighing).
                let spec = &self.cfg.spec;
                let room_kg = ((spec.capacity_kg - c.load_kg) / 75.0).floor().max(0.0) as u32;
                let capacity = c.people()
                    + room_kg.min(spec.capacity_people - c.people().min(spec.capacity_people));
                let mut waiting_conv = 0u32;
                for d in [Dir::Up, Dir::Down] {
                    let mut m = c.pickups[d.idx()];
                    while m != 0 {
                        let f = m.trailing_zeros() as usize;
                        m &= m - 1;
                        waiting_conv += self.waiting[f][d.idx()].len() as u32;
                    }
                }
                CarView {
                    id: c.id,
                    available: self.car_available(c.id),
                    start: c.next_stoppable(&self.cfg.spec, h, self.cfg.floors),
                    at_start: c.vel == 0.0,
                    heading,
                    car_calls: c.car_calls,
                    pickups: [
                        c.pickups[0] | c.dd_pickups[0],
                        c.pickups[1] | c.dd_pickups[1],
                    ],
                    drops,
                    riders: c.people(),
                    rider_dests: c.riders.iter().map(|&p| self.pax[p].to).collect(),
                    assigned,
                    assigned_waiting: c.dd_assigned.len() as u32 + waiting_conv,
                    capacity,
                    full: c.people() as f64
                        >= self.cfg.bypass_share * self.cfg.spec.capacity_people as f64,
                    zone: c.zone,
                    bank: self.cfg.car_bank[c.id],
                }
            })
            .collect()
    }

    /// Send a command to `car` with the current leader's token. Returns
    /// whether the car accepted it.
    fn command(&mut self, car: usize) -> bool {
        let Some(tok) = self.leader_token else {
            return false;
        };
        if self.cars[car].accept_token(tok, self.cfg.fencing) {
            true
        } else {
            self.stats.fenced_rejected += 1;
            false
        }
    }

    fn give_dd(&mut self, car: usize, pid: usize) {
        let (from, dir) = (self.pax[pid].from, self.pax[pid].dir());
        let c = &mut self.cars[car];
        c.dd_assigned.push(pid);
        c.dd_pickups[dir.idx()] |= bit(from);
        c.park_target = None;
        self.pax[pid].car = Some(car);
    }

    fn give_hall(&mut self, car: usize, bank: usize, floor: Floor, dir: Dir) {
        self.hall[bank][floor as usize][dir.idx()].car = Some(car);
        let c = &mut self.cars[car];
        c.pickups[dir.idx()] |= bit(floor);
        c.park_target = None;
    }

    fn dispatch(&mut self) {
        if self.leader_token.is_none() {
            return;
        }
        let now = self.now();
        let timing = self.cfg.timing();
        // Destination requests.
        if !self.dd_unassigned.is_empty() {
            let pending = std::mem::take(&mut self.dd_unassigned);
            // Views change only when a request is given to a car.
            let mut views = self.views();
            for pid in pending {
                if self.pax[pid].state != PaxState::Waiting {
                    continue;
                }
                if self.pax[pid].retry_tick > self.tick {
                    self.dd_unassigned.push(pid);
                    continue;
                }
                let p = &self.pax[pid];
                let call = Call {
                    floor: p.from,
                    dir: p.dir(),
                    dest: Some(p.to),
                    age_s: now - p.leg_since,
                    bank: p.bank,
                };
                let view = GroupView {
                    now,
                    cars: &views,
                    floors: self.cfg.floors,
                    timing,
                };
                match self.dispatcher.assign(&call, &view) {
                    Some(c) if self.command(c) => {
                        self.give_dd(c, pid);
                        views = self.views();
                    }
                    _ => {
                        self.pax[pid].retry_tick = self.tick + (1.0 / self.cfg.dt).round() as u64;
                        self.dd_unassigned.push(pid);
                    }
                }
            }
        }
        // Load bypass: a loaded car gives back the hall calls it would
        // stop for (except where it stops anyway), so another car takes them.
        for i in 0..self.cars.len() {
            let c = &self.cars[i];
            if (c.people() as f64) < self.cfg.bypass_share * self.cfg.spec.capacity_people as f64 {
                continue;
            }
            let bank = self.cfg.car_bank[i];
            for d in [Dir::Up, Dir::Down] {
                let give = self.cars[i].pickups[d.idx()] & !self.cars[i].car_calls;
                let mut m = give;
                while m != 0 {
                    let f = m.trailing_zeros() as usize;
                    m &= m - 1;
                    if self.hall[bank][f][d.idx()].car == Some(i) {
                        self.hall[bank][f][d.idx()].car = None;
                        self.stats.reassigned_bypass += 1;
                    }
                }
                self.cars[i].pickups[d.idx()] &= !give;
            }
        }
        // Hall calls (pushed).
        if !self.dispatcher.shared_calls() {
            for bank in 0..self.hall.len() {
                for f in 0..self.cfg.floors {
                    for dir in [Dir::Up, Dir::Down] {
                        let hc = self.hall[bank][f as usize][dir.idx()];
                        if !hc.on || hc.car.is_some() {
                            continue;
                        }
                        let call = Call {
                            floor: f,
                            dir,
                            dest: None,
                            age_s: now - hc.since,
                            bank,
                        };
                        let views = self.views();
                        let view = GroupView {
                            now,
                            cars: &views,
                            floors: self.cfg.floors,
                            timing,
                        };
                        if let Some(c) = self.dispatcher.assign(&call, &view) {
                            if self.command(c) {
                                self.give_hall(c, bank, f, dir);
                            }
                        }
                    }
                }
            }
        }
        // Idle cars pull work.
        for i in 0..self.cars.len() {
            let c = &self.cars[i];
            if !self.car_available(i)
                || c.state != CarState::Idle
                || c.all_stops() != 0
                || !c.riders.is_empty()
            {
                continue;
            }
            let bank = self.cfg.car_bank[i];
            let mut pending = Vec::new();
            for f in 0..self.cfg.floors {
                for dir in [Dir::Up, Dir::Down] {
                    let hc = self.hall[bank][f as usize][dir.idx()];
                    if hc.on && hc.car.is_none() {
                        pending.push(Call {
                            floor: f,
                            dir,
                            dest: None,
                            age_s: now - hc.since,
                            bank,
                        });
                    }
                }
            }
            if pending.is_empty() {
                continue;
            }
            let views = self.views();
            let view = GroupView {
                now,
                cars: &views,
                floors: self.cfg.floors,
                timing,
            };
            if let Some(k) = self.dispatcher.pick_for_idle(i, &pending, &view) {
                let call = pending[k];
                if self.command(i) {
                    self.give_hall(i, bank, call.floor, call.dir);
                }
            }
        }
    }

    /// Run one dispatch round now (when a request should get its car
    /// letter at once rather than on the next step).
    pub fn dispatch_now(&mut self) {
        if self.mode == Mode::Normal
            || matches!(
                self.mode,
                Mode::Power {
                    service_car: Some(_),
                    ..
                }
            )
        {
            self.dispatch();
        }
    }

    /// `normal`, `fire` or `power`.
    pub fn mode_name(&self) -> &'static str {
        match self.mode {
            Mode::Normal => "normal",
            Mode::Fire { .. } => "fire",
            Mode::Power { .. } => "power",
        }
    }

    /// Hall calls of bank 0 that are registered now: (floor, direction,
    /// car it is assigned to).
    pub fn hall_calls_on(&self) -> Vec<(Floor, Dir, Option<usize>)> {
        let mut out = Vec::new();
        for (f, h) in self.hall[0].iter().enumerate() {
            for d in [Dir::Up, Dir::Down] {
                if h[d.idx()].on {
                    out.push((f as Floor, d, h[d.idx()].car));
                }
            }
        }
        out
    }

    /// A new leader announces its fencing token to every car before it
    /// sends anything else, so that no car will take an older leader's
    /// command afterwards. Returns how many cars took it.
    pub fn announce_token(&mut self, token: u64) -> usize {
        let fencing = self.cfg.fencing;
        self.cars
            .iter_mut()
            .map(|c| c.accept_token(token, fencing))
            .filter(|&ok| ok)
            .count()
    }

    /// A command from a controller that may have been deposed: assign the
    /// hall call `(floor, dir)` of bank 0 to `car` with fencing token
    /// `token`. Returns whether the car accepted it.
    pub fn stale_assign(&mut self, token: u64, car: usize, floor: Floor, dir: Dir) -> bool {
        let fresh = self.leader_token.is_some_and(|t| t <= token);
        if !self.cars[car].accept_token(token, self.cfg.fencing) {
            self.stats.fenced_rejected += 1;
            return false;
        }
        if !fresh {
            self.stats.stale_accepted += 1;
        }
        let hc = self.hall[0][floor as usize][dir.idx()];
        if hc.on && hc.car.is_some_and(|c| c != car) {
            // The new controller gave it to another car; now two cars come.
            self.stats.double_assigned += 1;
            let c = &mut self.cars[car];
            c.pickups[dir.idx()] |= bit(floor);
            c.park_target = None;
        } else if hc.on {
            self.give_hall(car, 0, floor, dir);
        }
        true
    }

    /// A parking command from a controller that may have been deposed.
    pub fn stale_park(&mut self, token: u64, car: usize, floor: Floor) -> bool {
        let fresh = self.leader_token.is_some_and(|t| t <= token);
        if !self.cars[car].accept_token(token, self.cfg.fencing) {
            self.stats.fenced_rejected += 1;
            return false;
        }
        if !fresh {
            self.stats.stale_accepted += 1;
        }
        if self.cars[car].all_stops() == 0 {
            self.cars[car].park_target = Some(floor);
        }
        true
    }

    // ------------------------------------------------------------------
    // Car movement
    // ------------------------------------------------------------------

    fn hall_on_mask(&self, bank: usize, dir: Dir) -> u64 {
        let mut m = 0u64;
        for (f, h) in self.hall[bank].iter().enumerate() {
            if h[dir.idx()].on {
                m |= 1u64 << f;
            }
        }
        m
    }

    /// The stops car `i` drives to, per direction, and its car calls.
    fn stop_sets(&self, i: usize) -> ([u64; 2], u64) {
        let c = &self.cars[i];
        let full =
            c.people() as f64 >= self.cfg.bypass_share * self.cfg.spec.capacity_people as f64;
        let mut stops = [c.dd_pickups[0], c.dd_pickups[1]];
        if !full {
            stops[0] |= c.pickups[0];
            stops[1] |= c.pickups[1];
            let busy = c.all_stops() != 0 || !c.riders.is_empty() || c.moving().is_some();
            if self.dispatcher.shared_calls() && busy {
                let bank = self.cfg.car_bank[i];
                stops[0] |= self.hall_on_mask(bank, Dir::Up) & c.zone;
                stops[1] |= self.hall_on_mask(bank, Dir::Down) & c.zone;
            }
        }
        if c.full_here && c.vel == 0.0 && !c.riders.is_empty() {
            // Somebody here did not fit (their weight, perhaps) and called
            // again. Opening for them once more would change nothing: take
            // the people inside away first.
            let away = !bit(c.floor(self.cfg.floor_h));
            stops[0] &= away;
            stops[1] &= away;
        }
        (stops, c.car_calls)
    }

    /// The next floor car `i` should drive to, and whether its doors open
    /// there. LOOK: keep going while there is a stop ahead.
    fn choose_target(&self, i: usize) -> Option<(Floor, bool)> {
        let c = &self.cars[i];
        let h = self.cfg.floor_h;
        let (stops, any) = self.stop_sets(i);
        let moving = c.moving();
        let start = c.next_stoppable(&self.cfg.spec, h, self.cfg.floors);
        let first = moving.unwrap_or(c.heading);
        for (k, d) in [first, first.opposite()].into_iter().enumerate() {
            if moving.is_some() && k == 1 {
                break;
            }
            let ahead = ahead_mask(d, start, true);
            let same = (any | stops[d.idx()]) & ahead;
            if same != 0 {
                return Some((nearest(d, same), true));
            }
            let opp = stops[d.opposite().idx()] & ahead;
            if opp != 0 {
                return Some((farthest(d, opp), true));
            }
        }
        if let Some(p) = c.park_target {
            match moving {
                Some(d) if ahead_mask(d, start, true) & bit(p) != 0 => return Some((p, false)),
                Some(_) => {}
                None => return Some((p, false)),
            }
        }
        None
    }

    fn trace(&mut self, i: usize) {
        if self.trace_car == Some(i) {
            let c = &self.cars[i];
            let row = TraceRow {
                t: self.now(),
                state: c.state,
                pos_m: c.pos_m,
                vel: c.vel,
                people: c.people(),
            };
            if self.trace.last().is_none_or(|r| r.state != row.state) {
                self.trace.push(row);
            }
        }
    }

    fn apply(&mut self, i: usize, ev: Event) {
        let h = self.cfg.floor_h;
        match self.cars[i].apply(ev, h) {
            Ok(_) => self.trace(i),
            Err(e) => self.violation(format!(
                "car {} refused {:?}: {:?}",
                self.cars[i].name(),
                ev,
                e
            )),
        }
    }

    fn violation(&mut self, s: String) {
        self.stats.violations += 1;
        if self.stats.first_violations.len() < 8 {
            self.stats.first_violations.push(s);
        }
    }

    fn step_normal(&mut self, i: usize) {
        let h = self.cfg.floor_h;
        let dt = self.cfg.dt;
        let spec = self.cfg.spec.clone();
        match self.cars[i].state {
            CarState::Idle => {
                let Some((f, opens)) = self.choose_target(i) else {
                    return;
                };
                let here = self.cars[i].floor(h);
                if f == here && self.cars[i].level(h) {
                    if opens {
                        if !self.sensor_fault_at_door_zone(i) {
                            self.open_here(i);
                        }
                    } else {
                        self.cars[i].park_target = None;
                    }
                } else {
                    // By position, not by floor number: a car that levelled
                    // with the floor sensors may have to creep to where its
                    // drifted encoder sees this same floor.
                    let c = &mut self.cars[i];
                    let d = if f as f64 * h > c.measured_m() {
                        Dir::Up
                    } else {
                        Dir::Down
                    };
                    c.target = Some(f);
                    c.target_opens = opens;
                    self.apply(i, Event::Depart(d));
                }
            }
            CarState::MovingUp | CarState::MovingDown => {
                let next = self.cars[i].next_stoppable(&spec, h, self.cfg.floors);
                let (f, opens) = self.choose_target(i).unwrap_or((next, false));
                let p0 = self.cars[i].pos_m;
                let arrived = {
                    let c = &mut self.cars[i];
                    c.target = Some(f);
                    c.target_opens = opens;
                    c.drive(f as f64 * h, spec.rated_speed_mps, &spec, dt)
                };
                let arrived = match arrived {
                    Ok(a) => a,
                    Err(e) => {
                        self.violation(format!(
                            "car {} could not move: {e:?}",
                            self.cars[i].name()
                        ));
                        return;
                    }
                };
                if self.check_sensor(i, p0) {
                    return;
                }
                if arrived {
                    self.apply(i, Event::Arrived);
                    let c = &mut self.cars[i];
                    c.target = None;
                    if opens {
                        if !self.sensor_fault_at_door_zone(i) {
                            self.open_here(i);
                        }
                    } else if c.park_target == Some(f) {
                        c.park_target = None;
                    }
                }
            }
            CarState::DoorsOpening => {
                if let Err(e) = self.cars[i].move_doors(true, &spec, dt) {
                    self.violation(format!("car {} doors: {e:?}", self.cars[i].name()));
                }
                if self.cars[i].door >= 1.0 {
                    self.apply(i, Event::DoorsFullyOpen);
                    let now = self.now();
                    let c = &mut self.cars[i];
                    c.open_since = now;
                    c.transfer_until = now;
                }
            }
            CarState::DoorsOpen => self.step_transfers(i),
            CarState::DoorsClosing => {
                if self.late_passenger(i) {
                    self.apply(i, Event::Reopen);
                    return;
                }
                let _ = self.cars[i].move_doors(false, &spec, dt);
                if self.cars[i].door == 0.0 {
                    self.apply(i, Event::DoorsFullyClosed);
                    self.after_close(i);
                }
            }
            CarState::OutOfService | CarState::FireService => {}
        }
    }

    /// The encoder plausibility check: when the car passes a floor's door
    /// zone sensor, the encoder must agree with that floor's level.
    /// Returns whether a fault was detected (the car is then out of service).
    fn check_sensor(&mut self, i: usize, p0: f64) -> bool {
        let c = &self.cars[i];
        if c.encoder_drift_per_m == 0.0 && c.encoder_bias_m == 0.0 {
            return false;
        }
        let h = self.cfg.floor_h;
        let (lo, hi) = if c.pos_m >= p0 {
            (p0, c.pos_m)
        } else {
            (c.pos_m, p0)
        };
        // The floor sensors, and the terminal switches near both ends of the
        // shaft: a car whose encoder is wrong there has to find out while it
        // can still stop.
        let ends = [TERMINAL_M, (self.cfg.floors - 1) as f64 * h - TERMINAL_M];
        let crossed = hi > lo
            && ((lo / h).ceil() <= (hi / h).floor() || ends.iter().any(|&e| lo <= e && e <= hi));
        if crossed && self.cfg.sensor_check && c.encoder_bias_m.abs() > DOOR_ZONE_M {
            self.stats.sensor_faults_detected += 1;
            if std::mem::take(&mut self.auto_repair[i]) {
                // Out of service only because of an outage that is over; now
                // it needs a repair before it comes back.
                self.cars[i].fault = Some(FaultKind::Sensor);
            } else {
                self.fail_car(i, FaultKind::Sensor);
            }
            return true;
        }
        false
    }

    /// The same check at rest, before the doors open: a car whose encoder
    /// drifted since the last floor can stop short of (or past) this one
    /// without passing its sensor. Returns whether a fault was detected.
    fn sensor_fault_at_door_zone(&mut self, i: usize) -> bool {
        let h = self.cfg.floor_h;
        let c = &self.cars[i];
        let off = (c.pos_m - c.floor(h) as f64 * h).abs();
        if !self.cfg.sensor_check || off <= DOOR_ZONE_M {
            return false;
        }
        self.stats.sensor_faults_detected += 1;
        self.fail_car(i, FaultKind::Sensor);
        true
    }

    /// Whether car `i` stands at floor `f`, judged by the floor's door zone
    /// sensor (or, with the check off, by the encoder alone).
    fn stands_at(&self, i: usize, f: Floor) -> bool {
        let c = &self.cars[i];
        let level = f as f64 * self.cfg.floor_h;
        c.vel == 0.0
            && if self.cfg.sensor_check {
                (c.pos_m - level).abs() <= DOOR_ZONE_M
            } else {
                (c.measured_m() - level).abs() < 1e-6
            }
    }

    /// Doors open at the current floor: choose the lantern, answer calls.
    fn open_here(&mut self, i: usize) {
        let h = self.cfg.floor_h;
        let f = self.cars[i].floor(h);
        let d = self.cars[i].heading;
        let (stops, any) = self.stop_sets(i);
        let all = any | stops[0] | stops[1];
        let ahead_after = all & ahead_mask(d, f, false) != 0;
        let lantern = if stops[d.idx()] & bit(f) != 0 {
            Some(d)
        } else if stops[d.opposite().idx()] & bit(f) != 0 && !ahead_after {
            Some(d.opposite())
        } else if ahead_after || !self.waiting[f as usize][d.idx()].is_empty() {
            Some(d)
        } else if !self.waiting[f as usize][d.opposite().idx()].is_empty() {
            Some(d.opposite())
        } else {
            None
        };
        let bank = self.cfg.car_bank[i];
        {
            let c = &mut self.cars[i];
            c.car_calls &= !bit(f);
            c.lantern = lantern;
            if let Some(l) = lantern {
                c.heading = l;
                c.pickups[l.idx()] &= !bit(f);
                c.dd_pickups[l.idx()] &= !bit(f);
            }
        }
        if let Some(l) = lantern {
            let hc = self.hall[bank][f as usize][l.idx()];
            if hc.on {
                self.hall[bank][f as usize][l.idx()] = HallCall::default();
                self.stats.hall_calls_served += 1;
                if let Some(other) = hc.car.filter(|&o| o != i) {
                    self.cars[other].pickups[l.idx()] &= !bit(f);
                }
            }
        }
        // The doors open only where the car believes it is level; the
        // invariant checker compares with the true position.
        let off = (self.cars[i].pos_m - f as f64 * h).abs();
        if off > 0.005 {
            let c = &mut self.cars[i];
            c.mislevel_openings += 1;
            c.mislevel_max_m = c.mislevel_max_m.max(off);
        }
        self.stats.stops += 1;
        self.apply(i, Event::OpenDoors);
    }

    fn eligible_to_board(&self, i: usize, pid: usize, lantern: Dir) -> bool {
        let p = &self.pax[pid];
        let c = &self.cars[i];
        p.dir() == lantern
            && c.zone & bit(p.to) != 0
            && self.cfg.car_bank[i] == p.bank
            && if p.dd { p.car == Some(i) } else { true }
    }

    fn step_transfers(&mut self, i: usize) {
        let now = self.now();
        let h = self.cfg.floor_h;
        let spec = self.cfg.spec.clone();
        if now + 1e-9 < self.cars[i].transfer_until {
            return;
        }
        let f = self.cars[i].floor(h);
        // People out first.
        if let Some(&pid) = self.cars[i].riders.iter().find(|&&p| self.pax[p].to == f) {
            let m = self.pax[pid].mass_kg;
            self.cars[i].alight(pid, m);
            self.cars[i].moved_here += 1;
            self.cars[i].transfer_until = now + spec.transfer_s;
            self.arrive_leg(pid, f);
            return;
        }
        // Then in, in arrival order.
        if let Some(l) = self.cars[i].lantern {
            if !self.cars[i].full_here {
                let q = &self.waiting[f as usize][l.idx()];
                if let Some(k) = q.iter().position(|&p| self.eligible_to_board(i, p, l)) {
                    let pid = q[k];
                    match self.cars[i].board(pid, self.pax[pid].mass_kg, &spec) {
                        Ok(()) => {
                            self.waiting[f as usize][l.idx()].remove(k);
                            let to = self.pax[pid].to;
                            let c = &mut self.cars[i];
                            c.car_calls |= bit(to);
                            c.moved_here += 1;
                            c.transfer_until = now + spec.transfer_s;
                            c.dd_assigned.retain(|&p| p != pid);
                            let p = &mut self.pax[pid];
                            p.wait_s += now - p.leg_since;
                            p.board_s.get_or_insert(now);
                            p.state = PaxState::Riding;
                            p.car = Some(i);
                            return;
                        }
                        Err(Refusal::OverCapacityPeople | Refusal::OverCapacityKg) => {
                            self.cars[i].full_here = true;
                        }
                        Err(e) => self.violation(format!("board refused: {e:?}")),
                    }
                }
            }
        }
        let c = &self.cars[i];
        if now + 1e-9 >= c.open_since + spec.min_dwell_s {
            self.apply(i, Event::CloseDoors);
        }
    }

    fn late_passenger(&self, i: usize) -> bool {
        let c = &self.cars[i];
        if c.reopens >= self.cfg.spec.max_reopens || c.full_here {
            return false;
        }
        let Some(l) = c.lantern else { return false };
        if c.people() >= self.cfg.spec.capacity_people {
            return false;
        }
        let f = c.floor(self.cfg.floor_h);
        self.waiting[f as usize][l.idx()]
            .iter()
            .any(|&p| self.eligible_to_board(i, p, l))
    }

    fn after_close(&mut self, i: usize) {
        let now = self.now();
        let h = self.cfg.floor_h;
        let f = self.cars[i].floor(h);
        if self.cars[i].moved_here == 0 {
            self.stats.wasted_stops += 1;
        }
        let lantern = self.cars[i].lantern.take();
        self.cars[i].idle_since = now;
        let Some(l) = lantern else { return };
        // People left behind (car full): conventional ones press again,
        // destination-dispatch ones are told another car.
        let bank = self.cfg.car_bank[i];
        let left: Vec<usize> = self.waiting[f as usize][l.idx()]
            .iter()
            .copied()
            .filter(|&p| self.eligible_to_board(i, p, l))
            .collect();
        let mut pressed = false;
        for pid in left {
            if self.pax[pid].dd {
                self.cars[i].dd_assigned.retain(|&p| p != pid);
                self.pax[pid].car = None;
                self.pax[pid].reassigned += 1;
                self.stats.reannounced += 1;
                self.dd_unassigned.push(pid);
            } else if !pressed {
                pressed = true;
                if self.press_hall_bank(bank, f, l) {
                    self.stats.reregistered_full += 1;
                }
            }
        }
        self.recompute_dd(i);
    }

    fn recompute_dd(&mut self, i: usize) {
        let mut m = [0u64, 0u64];
        for &p in &self.cars[i].dd_assigned {
            let p = &self.pax[p];
            m[p.dir().idx()] |= bit(p.from);
        }
        self.cars[i].dd_pickups = m;
    }

    /// Passenger `pid` steps out at `f`: delivered, or on to the next leg.
    fn arrive_leg(&mut self, pid: usize, f: Floor) {
        let now = self.now();
        let p = &mut self.pax[pid];
        p.car = None;
        if p.final_to != f {
            // Change cars at the lobby (zoning).
            self.stats.transfers += 1;
            let to = p.final_to;
            p.from = f;
            p.to = to;
            p.bank = self
                .cfg
                .zones
                .iter()
                .position(|z| z & bit(f) != 0 && z & bit(to) != 0)
                .unwrap_or(0);
            p.leg_since = now;
            p.state = PaxState::Waiting;
            self.enqueue(pid);
            return;
        }
        if p.done_s.is_some() {
            self.stats.duplicate_deliveries += 1;
            return;
        }
        p.state = PaxState::Delivered;
        p.done_s = Some(now);
        self.active -= 1;
        let (wait, journey) = (p.wait_s, now - p.arrive_s);
        self.stats.delivered += 1;
        self.stats.waits.push(wait);
        self.stats.journeys.push(journey);
        if wait > self.cfg.long_wait_s {
            self.stats.long_waits += 1;
        }
        let slot = (now / 300.0) as usize;
        if self.stats.delivered_by_5min.len() <= slot {
            self.stats.delivered_by_5min.resize(slot + 1, 0);
        }
        self.stats.delivered_by_5min[slot] += 1;
    }

    // ------------------------------------------------------------------
    // Faults, rescue, fire, power
    // ------------------------------------------------------------------

    /// Car `i` fails: it leaves service, stops, and its calls go to other
    /// cars.
    pub fn fail_car(&mut self, i: usize, kind: FaultKind) {
        // The first fault of its own stays: a power cut does not repair a
        // broken car. A car that only lacked power can still break down.
        if matches!(
            self.cars[i].fault,
            Some(FaultKind::Drive | FaultKind::Sensor)
        ) {
            return;
        }
        self.apply(i, Event::Fault);
        let bank = self.cfg.car_bank[i];
        let c = &mut self.cars[i];
        c.fault = Some(kind);
        c.target = None;
        c.park_target = None;
        c.car_calls = 0;
        let pickups = std::mem::take(&mut c.pickups);
        c.dd_pickups = [0, 0];
        let assigned = std::mem::take(&mut c.dd_assigned);
        for d in [Dir::Up, Dir::Down] {
            let mut m = pickups[d.idx()];
            while m != 0 {
                let f = m.trailing_zeros() as usize;
                m &= m - 1;
                let hc = &mut self.hall[bank][f][d.idx()];
                if hc.car == Some(i) {
                    hc.car = None;
                    self.stats.reassigned_breakdown += 1;
                }
            }
        }
        for pid in assigned {
            self.pax[pid].car = None;
            self.pax[pid].reassigned += 1;
            self.stats.reassigned_breakdown += 1;
            self.stats.reannounced += 1;
            self.dd_unassigned.push(pid);
        }
        // The car had answered the call of this floor and people were still
        // getting in: whoever is left on the landing presses again.
        if let Some(l) = self.cars[i].lantern.take() {
            let f = self.cars[i].floor(self.cfg.floor_h);
            let left = self.waiting[f as usize][l.idx()]
                .iter()
                .any(|&p| !self.pax[p].dd && self.pax[p].bank == bank);
            if left && self.press_hall_bank(bank, f, l) {
                self.stats.reassigned_breakdown += 1;
            }
        }
        self.rescue[i] = if kind == FaultKind::Power {
            Rescue::None
        } else {
            Rescue::Stopping
        };
    }

    /// Start an encoder drift on car `i`: the encoder gains `per_m` metres
    /// of error per metre travelled.
    pub fn sensor_fault(&mut self, i: usize, per_m: f64) {
        self.cars[i].encoder_drift_per_m = per_m;
    }

    /// Put a repaired car back in service (once its rescue is over).
    /// Returns whether it was repaired: only in normal service, because a
    /// car handed back during a fire or an outage would drive around the
    /// procedure that is running.
    pub fn repair_car(&mut self, i: usize) -> bool {
        if self.mode != Mode::Normal || !self.back_in_service(i) {
            return false;
        }
        let c = &mut self.cars[i];
        c.encoder_bias_m = 0.0;
        c.encoder_drift_per_m = 0.0;
        true
    }

    /// Car `i`, parked after its rescue or its return on the generator,
    /// takes calls again. Nothing on it is repaired by this.
    fn back_in_service(&mut self, i: usize) -> bool {
        if self.cars[i].state != CarState::OutOfService || self.rescue[i] != Rescue::Parked {
            return false;
        }
        self.rescue[i] = Rescue::None;
        self.apply(i, Event::Repair);
        self.cars[i].idle_since = self.now();
        true
    }

    /// Whether anything can be driven: mains power, or a running generator.
    fn powered(&self) -> bool {
        let now = self.now();
        self.generator_ready_at
            .is_none_or(|at| now >= at && now >= self.gen_down_until)
    }

    /// Whether mains power is out (in a fire recall too).
    pub fn mains_out(&self) -> bool {
        self.generator_ready_at.is_some()
    }

    fn fire_floor(&self) -> Option<Floor> {
        match self.mode {
            Mode::Fire { fire_floor, .. } => Some(fire_floor),
            _ => None,
        }
    }

    /// The rescue state of car `i`.
    pub fn rescue_state(&self, i: usize) -> Rescue {
        self.rescue[i]
    }

    fn release_riders(&mut self, i: usize, f: Floor, evacuate: bool) {
        let now = self.now();
        let riders = std::mem::take(&mut self.cars[i].riders);
        self.cars[i].load_kg = 0.0;
        self.cars[i].car_calls = 0;
        for pid in riders {
            self.stats.released += 1;
            let p = &mut self.pax[pid];
            p.car = None;
            if evacuate {
                p.state = PaxState::Evacuated;
                self.active -= 1;
                continue;
            }
            if p.final_to == f {
                self.arrive_leg(pid, f);
                continue;
            }
            // They still want to go: wait again from here, through the
            // lobby when no car serves both floors.
            let (to, bank) = self.first_leg(f, self.pax[pid].final_to);
            let p = &mut self.pax[pid];
            p.from = f;
            p.to = to;
            p.bank = bank;
            p.leg_since = now;
            p.state = PaxState::Waiting;
            self.enqueue(pid);
        }
    }

    /// Drive car `i` (doors closed) to floor `f` without stopping on the
    /// way: if it is moving away, it stops at the next floor it can and
    /// turns. Returns whether it is at `f` and stopped.
    fn drive_nonstop(&mut self, i: usize, f: Floor, speed: f64) -> bool {
        let h = self.cfg.floor_h;
        let spec = self.cfg.spec.clone();
        let c = &self.cars[i];
        let target_m = f as f64 * h;
        if c.vel == 0.0 && (c.measured_m() - target_m).abs() < 1e-9 {
            return true;
        }
        // Moving away from `f`, or toward it but too close to stop there.
        let room = (target_m - c.measured_m()) * c.vel.signum();
        let past = c.vel != 0.0
            && room
                < physics::stopping_distance(c.vel.abs(), spec.accel_mps2)
                    - c.vel.abs() * self.cfg.dt
                    - 1e-6;
        let goal = if past {
            c.next_stoppable(&spec, h, self.cfg.floors) as f64 * h
        } else {
            target_m
        };
        let p0 = c.pos_m;
        match self.cars[i].drive(goal, speed, &spec, self.cfg.dt) {
            Ok(arrived) => !self.check_sensor(i, p0) && arrived && !past,
            Err(e) => {
                self.violation(format!("car {} could not move: {e:?}", self.cars[i].name()));
                false
            }
        }
    }

    /// Where a rescued car lets its people out: the nearest floor, but
    /// never the floor that is on fire (then the floor next to it, the
    /// lower one when both are as near).
    fn rescue_floor(&self, i: usize) -> Floor {
        let h = self.cfg.floor_h;
        let top = self.cfg.floors - 1;
        // The floor sensors know where the floors really are.
        let pos = self.cars[i].pos_m;
        let f = (pos / h).round().clamp(0.0, top as f64) as Floor;
        if self.fire_floor() != Some(f) {
            return f;
        }
        let above = pos > f as f64 * h + DOOR_ZONE_M;
        if f == 0 || (above && f < top) {
            f + 1
        } else {
            f - 1
        }
    }

    /// One braking step of a car in rescue; returns whether it stands. A car
    /// that only an outage stopped goes back to work without a repair, so the
    /// sensors that it passes still have to check its encoder.
    fn brake_in_rescue(&mut self, i: usize) -> bool {
        let p0 = self.cars[i].pos_m;
        let stands = self.cars[i].brake(&self.cfg.spec, self.cfg.dt);
        if self.auto_repair[i] {
            self.check_sensor(i, p0);
        }
        stands
    }

    /// One step of the rescue of a broken car. Braking needs no power;
    /// everything else waits for the mains or the generator. A rescue
    /// moves at inspection speed and draws a few kW, so it fits on the
    /// generator beside the one car that is running there.
    fn step_out_of_service(&mut self, i: usize) {
        let h = self.cfg.floor_h;
        let dt = self.cfg.dt;
        let spec = self.cfg.spec.clone();
        if !self.powered() {
            self.brake_in_rescue(i);
            return;
        }
        let here = (self.cars[i].pos_m / h).round() as Floor;
        let fire_here = self.fire_floor() == Some(here);
        match self.rescue[i] {
            Rescue::None | Rescue::Parked => {}
            Rescue::Stopping => {
                if self.cars[i].door > 0.0 && !fire_here {
                    // Stopped at a floor with doors open: just let people out.
                    self.rescue[i] = Rescue::Releasing;
                } else if self.cars[i].door > 0.0 && self.cars[i].riders.is_empty() {
                    self.rescue[i] = Rescue::Closing;
                } else if self.brake_in_rescue(i) {
                    self.rescue[i] = Rescue::Levelling(self.rescue_floor(i));
                }
            }
            Rescue::Levelling(f) => {
                if self.fire_floor() == Some(f) {
                    // The alarm came during the rescue: stop, choose again.
                    self.rescue[i] = Rescue::Stopping;
                    return;
                }
                if self.cars[i].door > 0.0 {
                    // It broke down with its doors open on the fire floor.
                    let _ = self.cars[i].move_doors(false, &spec, dt);
                    return;
                }
                let bias = self.cars[i].encoder_bias_m;
                let goal = f as f64 * h + bias;
                match self.cars[i].drive(goal, spec.inspection_speed_mps, &spec, dt) {
                    Ok(true) => self.rescue[i] = Rescue::Releasing,
                    Ok(false) => {}
                    Err(e) => self.violation(format!("rescue move refused: {e:?}")),
                }
            }
            Rescue::Releasing if fire_here => {
                // The alarm for this floor came while the doors opened.
                self.rescue[i] = if self.cars[i].riders.is_empty() {
                    Rescue::Closing
                } else {
                    Rescue::Levelling(self.rescue_floor(i))
                };
            }
            Rescue::Releasing => {
                let _ = self.cars[i].move_doors(true, &spec, dt);
                if self.cars[i].door >= 1.0 {
                    // In a fire nobody goes back to waiting for a lift.
                    let evacuate = self.fire_floor().is_some();
                    self.release_riders(i, here, evacuate);
                    self.rescue[i] = Rescue::Closing;
                }
            }
            Rescue::Closing => {
                let _ = self.cars[i].move_doors(false, &spec, dt);
                if self.cars[i].door == 0.0 {
                    self.cars[i].door_cycles += 1;
                    self.rescue[i] = Rescue::Parked;
                }
            }
        }
    }

    /// Fire alarm at `fire_floor`: recall every car (phase I), in normal
    /// service and during a power loss (then on the generator, one car at
    /// a time). Only a broken car is not recalled: its own rescue lets its
    /// people out at a floor that is not on fire.
    pub fn fire_alarm(&mut self, fire_floor: Floor) {
        let recall = if fire_floor == 0 {
            self.cfg.fire_alternate_floor
        } else {
            0
        };
        let now = self.now();
        for i in 0..self.cars.len() {
            self.apply(i, Event::FireRecall);
            if self.cars[i].state == CarState::OutOfService {
                continue;
            }
            let c = &mut self.cars[i];
            c.car_calls = 0;
            c.pickups = [0, 0];
            c.dd_pickups = [0, 0];
            c.dd_assigned.clear();
            c.park_target = None;
            c.target = None;
            c.special_target = Some(recall);
        }
        for bank in &mut self.hall {
            for f in bank.iter_mut() {
                *f = [HallCall::default(); 2];
            }
        }
        // Everyone waiting takes the stairs.
        for q in &mut self.waiting {
            for d in q.iter_mut() {
                for pid in d.drain(..) {
                    self.pax[pid].state = PaxState::Evacuated;
                    self.stats.evacuated += 1;
                    self.active -= 1;
                }
            }
        }
        self.dd_unassigned.clear();
        self.recall_turn = None;
        self.mode = Mode::Fire {
            fire_floor,
            recall_floor: recall,
            since: now,
            all_recalled_at: None,
            resetting: false,
        };
    }

    /// Fire alarm reset: every car finishes its recall first (somebody may
    /// still be inside), then closes its doors and returns to service.
    pub fn fire_reset(&mut self) {
        if let Mode::Fire { resetting, .. } = &mut self.mode {
            *resetting = true;
        }
    }

    /// Whether car `i` may drive now in a fire recall on the generator: one
    /// car at a time, cars with people inside first.
    fn has_recall_turn(&mut self, i: usize, recall: Floor) -> bool {
        let on_its_way =
            |s: &Sim, c: usize| s.cars[c].state == CarState::FireService && !s.stands_at(c, recall);
        if !self.recall_turn.is_some_and(|c| on_its_way(self, c)) {
            self.recall_turn = (0..self.cars.len())
                .filter(|&c| on_its_way(self, c))
                .min_by_key(|&c| (self.cars[c].riders.is_empty(), c));
        }
        self.recall_turn == Some(i)
    }

    fn step_fire(&mut self, i: usize) {
        let Mode::Fire {
            recall_floor,
            resetting,
            ..
        } = self.mode.clone()
        else {
            return;
        };
        let spec = self.cfg.spec.clone();
        let dt = self.cfg.dt;
        let at_recall = self.stands_at(i, recall_floor);
        if self.mains_out()
            && (!self.powered() || (!at_recall && !self.has_recall_turn(i, recall_floor)))
        {
            // No power, or not this car's turn on the generator. A sensor
            // that it passes while it brakes counts like any other.
            let p0 = self.cars[i].pos_m;
            self.cars[i].brake(&spec, dt);
            self.check_sensor(i, p0);
            return;
        }
        if at_recall {
            self.cars[i].special_target = None;
            if !resetting || !self.cars[i].riders.is_empty() {
                // Parked at the recall floor: doors open, people out.
                if self.cars[i].door < 1.0 {
                    let _ = self.cars[i].move_doors(true, &spec, dt);
                }
                if self.cars[i].door >= 1.0 && !self.cars[i].riders.is_empty() {
                    self.release_riders(i, recall_floor, true);
                }
            } else if self.cars[i].door > 0.0 {
                // The alarm is reset and nobody is inside: back to service.
                let _ = self.cars[i].move_doors(false, &spec, dt);
                if self.cars[i].door == 0.0 {
                    self.cars[i].door_cycles += 1;
                }
            } else {
                self.apply(i, Event::FireReset);
                self.cars[i].idle_since = self.now();
            }
            return;
        }
        // Not there yet: close the doors first, then go nonstop.
        if self.cars[i].door > 0.0 {
            let _ = self.cars[i].move_doors(false, &spec, dt);
            return;
        }
        if self.drive_nonstop(i, recall_floor, spec.rated_speed_mps)
            && !self.sensor_fault_at_door_zone(i)
        {
            self.cars[i].special_target = None;
            let _ = self.cars[i].move_doors(true, &spec, dt);
        }
    }

    /// Mains power lost: every car stops; on the generator, cars are
    /// brought down to the lobby (one at a time when sequential), then one
    /// car stays in service. In a fire recall the recall goes on, on the
    /// generator. Broken cars keep their own fault and are left out.
    pub fn power_loss(&mut self) {
        if self.mains_out() {
            return;
        }
        let ready_at = self.now() + self.cfg.generator_start_s;
        self.generator_ready_at = Some(ready_at);
        self.recall_turn = None;
        if self.fire_floor().is_none() {
            self.start_power_return(ready_at);
        }
    }

    fn start_power_return(&mut self, gen_ready_at: f64) {
        let now = self.now();
        let mut order: Vec<usize> = (0..self.cars.len()).collect();
        // Cars with people inside first.
        order.sort_by_key(|&i| (self.cars[i].riders.is_empty(), i));
        for i in 0..self.cars.len() {
            if std::mem::take(&mut self.auto_repair[i]) {
                // Not broken: still on its way back from the last outage.
                self.cars[i].fault = None;
            }
            if self.cars[i].fault.is_some() {
                order.retain(|&o| o != i);
                continue;
            }
            if self.cars[i].door > 0.0 && self.cars[i].vel == 0.0 {
                let f = self.cars[i].floor(self.cfg.floor_h);
                self.release_riders(i, f, false);
            }
            self.fail_car(i, FaultKind::Power);
        }
        self.mode = Mode::Power {
            since: now,
            gen_ready_at,
            queue: order,
            returning: Vec::new(),
            returned: Vec::new(),
            all_returned_at: None,
            service_car: None,
        };
    }

    /// Mains power back: every car stopped by the outage levels at the
    /// nearest floor if it has to, lets anyone inside out, and returns to
    /// normal service. A fire recall simply goes on with full power.
    pub fn power_restored(&mut self) {
        self.generator_ready_at = None;
        self.recall_turn = None;
        if self.fire_floor().is_some() {
            return;
        }
        self.mode = Mode::Normal;
        let h = self.cfg.floor_h;
        for i in 0..self.cars.len() {
            if self.cars[i].fault != Some(FaultKind::Power) {
                continue;
            }
            let c = &self.cars[i];
            let f = (c.pos_m / h)
                .round()
                .clamp(0.0, (self.cfg.floors - 1) as f64);
            let level = c.vel == 0.0 && (c.pos_m - f * h).abs() < 1e-6;
            self.rescue[i] = if c.vel != 0.0 {
                Rescue::Stopping
            } else if !level {
                Rescue::Levelling(f as Floor)
            } else if c.door > 0.0 || !c.riders.is_empty() {
                Rescue::Releasing
            } else {
                Rescue::Parked
            };
            self.cars[i].fault = Some(FaultKind::Drive);
            self.auto_repair[i] = true;
        }
        self.settle_auto_repairs();
    }

    fn settle_auto_repairs(&mut self) {
        if self.mode != Mode::Normal {
            return;
        }
        for i in 0..self.cars.len() {
            if self.auto_repair[i] && self.back_in_service(i) {
                self.auto_repair[i] = false;
            }
        }
    }

    /// One step of the power sequence. Returns the cars whose encoder fault
    /// was found while they drove: their rescue begins with the next step.
    fn step_power(&mut self) -> Vec<usize> {
        let Mode::Power {
            gen_ready_at,
            mut queue,
            mut returning,
            mut returned,
            mut all_returned_at,
            mut service_car,
            since,
        } = self.mode.clone()
        else {
            return Vec::new();
        };
        let now = self.now();
        let spec = self.cfg.spec.clone();
        let dt = self.cfg.dt;
        let mut broke_down = Vec::new();
        // No power: every car still moving brakes, and the sensors that it
        // passes on the way are checked.
        let powered = self.powered();
        for i in 0..self.cars.len() {
            if self.cars[i].fault == Some(FaultKind::Power)
                && (!powered || !returning.contains(&i))
                && self.cars[i].vel != 0.0
            {
                let p0 = self.cars[i].pos_m;
                self.cars[i].brake(&spec, dt);
                if self.check_sensor(i, p0) {
                    broke_down.push(i);
                }
            }
        }
        // A car that breaks down on the way (its encoder drifts) leaves the
        // sequence; its own rescue takes over.
        let on_generator = |s: &Sim, i: usize| s.cars[i].fault == Some(FaultKind::Power);
        queue.retain(|&i| on_generator(self, i));
        returning.retain(|&i| on_generator(self, i));
        if powered {
            // Start cars down.
            let slots = if self.cfg.sequential_power_return {
                1
            } else {
                usize::MAX
            };
            while returning.len() < slots && !queue.is_empty() {
                returning.push(queue.remove(0));
            }
            // The generator carries only so many cars at once.
            let starting = returning
                .iter()
                .filter(|&&i| self.cars[i].vel != 0.0 || self.cars[i].door == 0.0)
                .count();
            if starting as f64 * self.cfg.car_peak_kw > self.cfg.generator_kw {
                self.stats.generator_trips += 1;
                self.gen_down_until = now + self.cfg.generator_restart_s;
                // Everyone goes back in the queue, in the same order.
                let mut back = std::mem::take(&mut returning);
                back.append(&mut queue);
                queue = back;
            } else {
                let mut done = Vec::new();
                for &i in &returning {
                    if self.stands_at(i, 0) {
                        if !self.cars[i].riders.is_empty() {
                            // Open, let people out.
                            let _ = self.cars[i].move_doors(true, &spec, dt);
                            if self.cars[i].door >= 1.0 {
                                self.release_riders(i, 0, false);
                                self.cars[i].door_cycles += 1;
                            }
                        } else if self.cars[i].door > 0.0 {
                            let _ = self.cars[i].move_doors(false, &spec, dt);
                            if self.cars[i].door == 0.0 {
                                done.push(i);
                            }
                        } else {
                            done.push(i);
                        }
                        continue;
                    }
                    if self.cars[i].door > 0.0 {
                        // Stopped at a floor with the doors open: close first.
                        let _ = self.cars[i].move_doors(false, &spec, dt);
                        continue;
                    }
                    if self.drive_nonstop(i, 0, spec.rated_speed_mps) {
                        self.sensor_fault_at_door_zone(i);
                    }
                }
                for i in done {
                    returning.retain(|&r| r != i);
                    returned.push(i);
                }
            }
            returning.retain(|&i| {
                let ok = on_generator(self, i);
                if !ok {
                    broke_down.push(i);
                }
                ok
            });
            if queue.is_empty() && returning.is_empty() {
                all_returned_at.get_or_insert(now);
                // One car back in service on the generator (another one if
                // that car breaks down; none if every car is broken).
                if service_car.is_none_or(|i| self.cars[i].state == CarState::OutOfService) {
                    service_car = returned.iter().copied().find(|&i| on_generator(self, i));
                    if let Some(keep) = service_car {
                        self.rescue[keep] = Rescue::Parked;
                        self.back_in_service(keep);
                    }
                }
            }
        }
        self.mode = Mode::Power {
            since,
            gen_ready_at,
            queue,
            returning,
            returned,
            all_returned_at,
            service_car,
        };
        broke_down
    }

    // ------------------------------------------------------------------
    // Parking
    // ------------------------------------------------------------------

    fn park_floor(&self, i: usize) -> Option<Floor> {
        let c = &self.cars[i];
        let h = self.cfg.floor_h;
        let here = c.floor(h);
        // Floors already covered by another idle or parking car.
        let mut covered = 0u64;
        for o in &self.cars {
            if o.id == i || !o.in_service() {
                continue;
            }
            if let Some(p) = o.park_target {
                covered |= bit(p);
            } else if o.state == CarState::Idle && o.all_stops() == 0 {
                covered |= bit(o.floor(h));
            }
        }
        match self.cfg.parking {
            Parking::None => None,
            Parking::Lobby => {
                let at_lobby = self
                    .cars
                    .iter()
                    .filter(|o| {
                        o.id != i
                            && o.in_service()
                            && (o.park_target == Some(0)
                                || (o.floor(h) == 0 && o.state == CarState::Idle))
                    })
                    .count();
                (here != 0 && c.zone & 1 != 0 && at_lobby < self.cars.len().div_ceil(2))
                    .then_some(0)
            }
            Parking::Predicted => {
                let mut counts: Vec<(u32, Floor)> = (0..self.cfg.floors)
                    .filter(|&f| c.zone & bit(f) != 0)
                    .map(|f| (self.demand.iter().map(|s| s[f as usize]).sum::<u32>(), f))
                    .filter(|&(n, _)| n > 0)
                    .collect();
                counts.sort_by(|a, b| b.0.cmp(&a.0).then(a.1.cmp(&b.1)));
                if counts
                    .iter()
                    .any(|&(_, f)| f == here && covered & bit(f) == 0)
                {
                    return None;
                }
                counts
                    .iter()
                    .find(|&&(_, f)| covered & bit(f) == 0)
                    .map(|&(_, f)| f)
                    .filter(|&f| f != here)
            }
        }
    }

    fn step_parking(&mut self) {
        if self.cfg.parking == Parking::None
            || self.mode != Mode::Normal
            || self.leader_token.is_none()
        {
            return;
        }
        let now = self.now();
        for i in 0..self.cars.len() {
            let c = &self.cars[i];
            if !c.in_service()
                || c.state != CarState::Idle
                || c.all_stops() != 0
                || c.park_target.is_some()
                || now - c.idle_since < self.cfg.park_after_s
            {
                continue;
            }
            if let Some(f) = self.park_floor(i) {
                if self.command(i) {
                    self.cars[i].park_target = Some(f);
                    self.stats.parking_moves += 1;
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // The step
    // ------------------------------------------------------------------

    /// Advance one step.
    pub fn step(&mut self) {
        let now = self.now();
        let slot = (now / DEMAND_SLOT_S) as u64;
        while self.demand_slot < slot {
            self.demand_slot += 1;
            let s = self.demand_slot as usize % DEMAND_SLOTS;
            self.demand[s].iter_mut().for_each(|x| *x = 0);
        }
        self.spawn_due();
        if self.mode == Mode::Normal
            || matches!(
                self.mode,
                Mode::Power {
                    service_car: Some(_),
                    ..
                }
            )
        {
            self.dispatch();
        }
        let mut broke_down = Vec::new();
        if matches!(self.mode, Mode::Power { .. }) {
            broke_down = self.step_power();
        }
        for i in 0..self.cars.len() {
            let was_moving = self.cars[i].vel != 0.0;
            match self.cars[i].state {
                CarState::OutOfService => {
                    if self.cars[i].fault != Some(FaultKind::Power) && !broke_down.contains(&i) {
                        self.step_out_of_service(i);
                    }
                }
                CarState::FireService => self.step_fire(i),
                _ => self.step_normal(i),
            }
            if !was_moving && self.cars[i].vel != 0.0 && self.cars[i].state == CarState::Idle {
                self.violation(format!("car {} moved while idle", self.cars[i].name()));
            }
        }
        if let Mode::Fire {
            all_recalled_at: None,
            recall_floor,
            ..
        } = self.mode
        {
            let parked = self.cars.iter().all(|c| {
                c.state == CarState::OutOfService
                    || (c.state == CarState::FireService
                        && self.stands_at(c.id, recall_floor)
                        && c.door >= 1.0)
            });
            if parked {
                if let Mode::Fire {
                    all_recalled_at, ..
                } = &mut self.mode
                {
                    *all_recalled_at = Some(now);
                }
            }
        }
        if let Mode::Fire {
            resetting: true, ..
        } = self.mode
        {
            if self.cars.iter().all(|c| c.state != CarState::FireService) {
                self.mode = Mode::Normal;
                if let Some(ready_at) = self.generator_ready_at {
                    // The mains failed too, and is still out.
                    self.start_power_return(ready_at);
                }
            }
        }
        self.settle_auto_repairs();
        self.step_parking();
        self.check_all();
        self.standby_energy(self.cfg.dt);
        self.tick += 1;
    }

    fn check_all(&mut self) {
        let fire = match self.mode {
            Mode::Fire { fire_floor, .. } => Some(fire_floor),
            _ => None,
        };
        for i in 0..self.cars.len() {
            let opening = self.cars[i].door > self.door_prev[i];
            self.door_prev[i] = self.cars[i].door;
            let v = self.cars[i].check_invariants(
                &self.cfg.spec,
                self.cfg.floor_h,
                self.cfg.floors,
                if opening { fire } else { None },
            );
            for s in v {
                let msg = format!("t={:.1} car {}: {s}", self.now(), self.cars[i].name());
                self.violation(msg);
            }
        }
    }

    fn standby_energy(&mut self, secs: f64) {
        let now = self.now();
        let spec = &self.cfg.spec;
        for c in &mut self.cars {
            let idle = c.state == CarState::Idle && c.all_stops() == 0;
            let asleep_from = c.idle_since + spec.sleep_after_s;
            let j = if idle && now >= asleep_from {
                spec.sleep_w * secs
            } else if idle && now + secs > asleep_from {
                spec.standby_w * (asleep_from - now) + spec.sleep_w * (now + secs - asleep_from)
            } else {
                spec.standby_w * secs
            };
            c.energy_standby_j += j;
        }
    }

    /// Nothing can happen until the next arrival: no one waiting or
    /// riding, every car parked and settled.
    fn quiet(&self) -> bool {
        let now = self.now();
        self.active == 0
            && self.mode == Mode::Normal
            && self.dd_unassigned.is_empty()
            && self.cars.iter().all(|c| {
                c.state == CarState::Idle
                    && c.door == 0.0
                    && c.all_stops() == 0
                    && c.riders.is_empty()
                    && c.park_target.is_none()
                    && now - c.idle_since >= self.cfg.park_after_s + self.cfg.dt
            })
            && self
                .hall
                .iter()
                .all(|b| b.iter().all(|f| !f[0].on && !f[1].on))
    }

    /// Run until virtual time `until`, jumping over quiet stretches.
    pub fn run_until(&mut self, until: f64) {
        let end_tick = (until / self.cfg.dt).round() as u64;
        while self.tick < end_tick {
            if self.quiet() {
                let next = self
                    .trips
                    .get(self.next_trip)
                    .map_or(until, |t| t.at_s.min(until));
                let target = ((next / self.cfg.dt).floor() as u64).min(end_tick);
                if target > self.tick + 1 {
                    let gap = (target - self.tick) as f64 * self.cfg.dt;
                    self.standby_energy(gap);
                    self.tick = target;
                    continue;
                }
            }
            self.step();
        }
    }

    /// Run until every trip has arrived and every passenger is delivered
    /// (or `max_s` is reached).
    pub fn run_all(&mut self, max_s: f64) {
        let last = self.trips.last().map_or(0.0, |t| t.at_s);
        self.run_until(last + self.cfg.dt);
        while self.now() < max_s && self.in_flight() > 0 {
            let t = (self.now() + 60.0).min(max_s);
            self.run_until(t);
        }
    }

    /// Waiting passengers at `floor` going `dir`.
    pub fn waiting_at(&self, floor: Floor, dir: Dir) -> &[usize] {
        &self.waiting[floor as usize][dir.idx()]
    }

    /// Destination-dispatch passengers waiting for a car letter.
    pub fn unassigned_requests(&self) -> usize {
        self.dd_unassigned.len()
    }

    /// The summary of the run so far.
    pub fn report(&self) -> SimReport {
        SimReport::from_sim(self)
    }
}

/// Nearest-rank percentile of `xs` (`q` from 0 to 1).
pub fn percentile(xs: &[f64], q: f64) -> f64 {
    if xs.is_empty() {
        return 0.0;
    }
    let mut v = xs.to_vec();
    v.sort_by(|a, b| a.total_cmp(b));
    let rank = ((q * v.len() as f64).ceil() as usize).clamp(1, v.len());
    v[rank - 1]
}

/// What a run measured.
#[derive(Debug, Clone, PartialEq)]
pub struct SimReport {
    /// Dispatcher.
    pub algorithm: String,
    /// Passengers created.
    pub passengers: u64,
    /// Delivered.
    pub delivered: u64,
    /// Still waiting or riding at the end (their wait so far is counted
    /// in the wait percentiles, so starvation shows).
    pub unserved: u64,
    /// Mean wait, s.
    pub wait_avg_s: f64,
    /// Wait percentiles, s.
    pub wait_p50_s: f64,
    /// 95th percentile wait.
    pub wait_p95_s: f64,
    /// 99th percentile wait.
    pub wait_p99_s: f64,
    /// Longest wait.
    pub wait_max_s: f64,
    /// Mean journey (arrival to destination), s.
    pub journey_avg_s: f64,
    /// 95th percentile journey.
    pub journey_p95_s: f64,
    /// 99th percentile journey.
    pub journey_p99_s: f64,
    /// Waits over the long-wait threshold (unserved counted too).
    pub long_waits: u64,
    /// Share of passengers with a long wait, percent.
    pub long_wait_pct: f64,
    /// Energy drawn by the drives (no regeneration), kWh.
    pub drive_kwh: f64,
    /// Energy returned by regeneration, kWh.
    pub regen_kwh: f64,
    /// Standby energy, kWh.
    pub standby_kwh: f64,
    /// Total with a regenerative drive, kWh.
    pub total_kwh_regen: f64,
    /// Total without regeneration, kWh.
    pub total_kwh_no_regen: f64,
    /// Watt-hours per delivered passenger (regenerative).
    pub wh_per_passenger: f64,
    /// Most deliveries in one 5-minute window.
    pub hc5_peak: u32,
    /// Stops with doors opened.
    pub stops: u64,
    /// Stops where nobody got in or out.
    pub wasted_stops: u64,
    /// Door cycles over all cars.
    pub door_cycles: u64,
    /// Kilometres travelled by all cars.
    pub km_travelled: f64,
    /// Safety invariant violations.
    pub violations: u64,
}

impl SimReport {
    fn from_sim(s: &Sim) -> SimReport {
        let now = s.now();
        let mut waits = s.stats.waits.clone();
        let mut unserved = 0;
        let mut long = s.stats.long_waits;
        for p in &s.pax {
            if matches!(p.state, PaxState::Waiting | PaxState::Riding) {
                unserved += 1;
                let w = p.wait_s
                    + if p.state == PaxState::Waiting {
                        now - p.leg_since
                    } else {
                        0.0
                    };
                waits.push(w);
                if w > s.cfg.long_wait_s {
                    long += 1;
                }
            }
        }
        let n = waits.len().max(1) as f64;
        let j = &s.stats.journeys;
        let drawn: f64 = s.cars.iter().map(|c| c.energy_drawn_j).sum();
        let regen: f64 = s.cars.iter().map(|c| c.energy_regen_j).sum();
        let standby: f64 = s.cars.iter().map(|c| c.energy_standby_j).sum();
        let r = |x: f64| crate::rng::round_to(x, 2);
        let total_regen = physics::kwh(drawn - regen + standby);
        SimReport {
            algorithm: s.dispatcher_name(),
            passengers: s.stats.spawned,
            delivered: s.stats.delivered,
            unserved,
            wait_avg_s: r(waits.iter().sum::<f64>() / n),
            wait_p50_s: r(percentile(&waits, 0.50)),
            wait_p95_s: r(percentile(&waits, 0.95)),
            wait_p99_s: r(percentile(&waits, 0.99)),
            wait_max_s: r(waits.iter().cloned().fold(0.0, f64::max)),
            journey_avg_s: r(j.iter().sum::<f64>() / j.len().max(1) as f64),
            journey_p95_s: r(percentile(j, 0.95)),
            journey_p99_s: r(percentile(j, 0.99)),
            long_waits: long,
            long_wait_pct: r(100.0 * long as f64 / n),
            drive_kwh: r(physics::kwh(drawn)),
            regen_kwh: r(physics::kwh(regen)),
            standby_kwh: r(physics::kwh(standby)),
            total_kwh_regen: r(total_regen),
            total_kwh_no_regen: r(physics::kwh(drawn + standby)),
            wh_per_passenger: r(total_regen * 1000.0 / (s.stats.delivered.max(1) as f64)),
            hc5_peak: s.stats.delivered_by_5min.iter().copied().max().unwrap_or(0),
            stops: s.stats.stops,
            wasted_stops: s.stats.wasted_stops,
            door_cycles: s.cars.iter().map(|c| c.door_cycles).sum(),
            km_travelled: r(s.cars.iter().map(|c| c.odometer_m).sum::<f64>() / 1000.0),
            violations: s.stats.violations,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch::{Collective, DestinationDispatch, Etd, NearestCar};
    use crate::traffic::{pattern_trips, Pattern};

    fn small(d: Box<dyn Dispatcher>, trips: Vec<Trip>) -> Sim {
        let cfg = SimConfig {
            floors: 12,
            cars: 2,
            car_bank: vec![0; 2],
            start_floors: vec![0; 2],
            zones: vec![all_floors(12)],
            ..SimConfig::default()
        };
        Sim::new(cfg, d, trips)
    }

    fn trip(at: f64, from: Floor, to: Floor) -> Trip {
        Trip {
            at_s: at,
            from,
            to,
            mass_kg: 75.0,
        }
    }

    #[test]
    fn one_passenger_is_carried_and_nothing_breaks() {
        for d in [
            Box::new(NearestCar) as Box<dyn Dispatcher>,
            Box::new(Collective),
            Box::new(Etd::default()),
            Box::new(DestinationDispatch::default()),
        ] {
            let mut s = small(d, vec![trip(1.0, 5, 9)]);
            s.run_all(600.0);
            assert_eq!(s.stats.delivered, 1, "{}", s.dispatcher_name());
            assert_eq!(s.stats.violations, 0, "{:?}", s.stats.first_violations);
            let p = &s.pax[0];
            assert!(p.wait_s > 5.0 && p.wait_s < 40.0, "wait {}", p.wait_s);
            assert!(p.done_s.unwrap() > p.board_s.unwrap());
        }
    }

    #[test]
    fn every_passenger_is_delivered_exactly_once_under_load() {
        let trips = pattern_trips(Pattern::Interfloor, 1100, 12, 900.0, 5);
        let n = trips.len() as u64;
        for d in [
            Box::new(NearestCar) as Box<dyn Dispatcher>,
            Box::new(Collective),
            Box::new(Etd::default()),
            Box::new(DestinationDispatch::default()),
        ] {
            let mut s = small(d, trips.clone());
            s.run_all(20_000.0);
            assert_eq!(s.stats.delivered, n, "{}", s.dispatcher_name());
            assert_eq!(s.stats.duplicate_deliveries, 0);
            assert_eq!(s.stats.violations, 0, "{:?}", s.stats.first_violations);
            assert!(s.cars.iter().all(|c| c.riders.is_empty()));
        }
    }

    #[test]
    fn a_car_never_takes_more_than_its_rated_load() {
        // 60 people at the lobby at once for one small car.
        let trips: Vec<Trip> = (0..60)
            .map(|k| trip(1.0 + k as f64 * 0.01, 0, 1 + (k % 11) as Floor))
            .collect();
        let mut s = small(Box::new(Etd::default()), trips);
        let mut most = 0;
        for _ in 0..30_000 {
            s.step();
            most = most.max(s.cars.iter().map(|c| c.people()).max().unwrap());
            if s.stats.delivered == 60 {
                break;
            }
        }
        assert_eq!(s.stats.delivered, 60);
        assert_eq!(most, 21, "cars fill up to the rated load and no further");
        assert!(
            s.stats.reregistered_full > 0,
            "the people left behind pressed again"
        );
        assert_eq!(s.stats.violations, 0);
    }

    #[test]
    fn zoning_sends_cross_zone_trips_through_the_lobby() {
        let cfg = SimConfig::default().zoned();
        assert_eq!(cfg.zones.len(), 2);
        let mut s = Sim::new(cfg, Box::new(Etd::default()), vec![trip(1.0, 5, 30)]);
        s.run_all(1_000.0);
        assert_eq!(s.stats.delivered, 1);
        assert_eq!(s.stats.transfers, 1);
        assert_eq!(s.stats.violations, 0);
    }

    #[test]
    fn a_forgotten_passengers_place_is_used_again() {
        let mut s = small(Box::new(Etd::default()), vec![]);
        let first = s.add_pax(5, 9, 75.0, false);
        s.forget_pax(first); // still waiting: not forgotten
        assert_eq!(s.add_pax(3, 1, 75.0, false), 1);
        s.run_all(300.0);
        s.forget_pax(first);
        assert_eq!(s.add_pax(2, 7, 75.0, false), first);
        s.run_until(s.now() + 200.0);
        assert_eq!((s.pax.len(), s.stats.delivered), (2, 3));
    }

    #[test]
    fn percentile_is_nearest_rank() {
        let xs: Vec<f64> = (1..=100).map(|x| x as f64).collect();
        assert_eq!(percentile(&xs, 0.5), 50.0);
        assert_eq!(percentile(&xs, 0.95), 95.0);
        assert_eq!(percentile(&xs, 0.99), 99.0);
        assert_eq!(percentile(&[], 0.5), 0.0);
    }
}
