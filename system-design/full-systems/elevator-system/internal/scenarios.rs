//! The deterministic scripts behind the regression golden files (the
//! lesson's worked examples).
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, `cmd/scenarios` prints it, and the
//! regression suite runs them again and compares. All three include this
//! one file (`#[path = ...] mod scenarios;`), so they can never drift
//! apart.
//!
//! Author: Animesh Kumar Dubey

use elevator_system::capacity::{plan_tower, up_peak, UpPeakInput, OFFICE};
use elevator_system::car::{car_name, Car, CarState, Dir, Event, FaultKind, Floor};
use elevator_system::dispatch::{Etd, GreedyNearest};
use elevator_system::election::{run_failover, FailoverConfig, FailoverReport, Failure};
use elevator_system::fleet::{
    maintenance_alerts, moves_when_growing, run_telemetry, Consumer, Fleet, KeyBy, LinkConfig,
    TelemetryReport, EVENT_EVERY_S,
};
use elevator_system::loadtest::day_table;
use elevator_system::physics::{peak_speed, travel_time, CarSpec};
use elevator_system::rng::{round_to, SplitMix64};
use elevator_system::sim::{all_floors, Parking, Rescue, Sim, SimConfig, SimReport};
use elevator_system::study::{building, comparison, day_runs, population, Config, SEED};
use elevator_system::traffic::{day_profile, generate, pattern_trips, Pattern, Segment, Trip};
use serde_json::{json, Value};

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("car_trip", car_trip()),
        ("dispatch_comparison", dispatch_comparison()),
        ("fairness_and_parking", fairness_and_parking()),
        ("failures", failures()),
        ("controller_failover", controller_failover()),
        ("fleet_and_capacity", fleet_and_capacity()),
        ("loadtest", loadtest()),
    ]
}

fn r1(x: f64) -> f64 {
    round_to(x, 1)
}

fn r3(x: f64) -> f64 {
    round_to(x, 3)
}

fn report_json(r: &SimReport) -> Value {
    json!({
        "passengers": r.passengers,
        "delivered": r.delivered,
        "wait_avg_s": r.wait_avg_s,
        "wait_p95_s": r.wait_p95_s,
        "wait_p99_s": r.wait_p99_s,
        "wait_max_s": r.wait_max_s,
        "long_wait_pct": r.long_wait_pct,
        "journey_avg_s": r.journey_avg_s,
        "journey_p95_s": r.journey_p95_s,
        "hc5_peak": r.hc5_peak,
        "stops": r.stops,
        "wasted_stops": r.wasted_stops,
        "kwh_regen": r.total_kwh_regen,
        "kwh_no_regen": r.total_kwh_no_regen,
        "wh_per_passenger": r.wh_per_passenger,
        "violations": r.violations,
    })
}

fn one_car(floors: Floor) -> SimConfig {
    SimConfig {
        floors,
        cars: 1,
        car_bank: vec![0],
        start_floors: vec![0],
        zones: vec![all_floors(floors)],
        ..SimConfig::default()
    }
}

// ----------------------------------------------------------------------
// Example 1: one car, its state machine, physics and energy
// ----------------------------------------------------------------------

/// Drive a lone car from `from` to `to` with `load_kg` inside and return
/// (seconds, kWh drawn, kWh regenerated).
fn run_energy(spec: &CarSpec, from: Floor, to: Floor, load_kg: f64) -> (f64, f64, f64) {
    let h = 3.6;
    let mut car = Car::new(0, from, h, all_floors(40));
    car.load_kg = load_kg;
    let dir = if to > from { Dir::Up } else { Dir::Down };
    car.apply(Event::Depart(dir), h).expect("doors are closed");
    let dt = 0.1;
    let mut t = 0.0;
    while !car
        .drive(to as f64 * h, spec.rated_speed_mps, spec, dt)
        .expect("closed")
    {
        t += dt;
    }
    let kwh = |j: f64| r3(j / 3.6e6);
    (r1(t + dt), kwh(car.energy_drawn_j), kwh(car.energy_regen_j))
}

/// Example 1: one car carries two people (lobby to 30, then 10 to 20 on
/// the way); the state machine trace, the motion profile, the safety
/// refusals, and energy with and without regenerative braking.
pub fn car_trip() -> Value {
    let cfg = one_car(40);
    let spec = cfg.spec.clone();
    let trips = vec![
        Trip {
            at_s: 1.0,
            from: 0,
            to: 30,
            mass_kg: 80.0,
        },
        Trip {
            at_s: 4.0,
            from: 10,
            to: 20,
            mass_kg: 70.0,
        },
    ];
    let mut sim = Sim::new(cfg, Box::new(Etd::default()), trips);
    sim.trace_car = Some(0);
    sim.run_all(600.0);
    let trace: Vec<Value> = sim
        .trace
        .iter()
        .map(|r| {
            json!({
                "t_s": r1(r.t),
                "state": r.state.name(),
                "floor": r1(r.pos_m / 3.6),
                "speed_mps": r1(r.vel),
                "people": r.people,
            })
        })
        .collect();
    let pax: Vec<Value> = sim
        .pax
        .iter()
        .map(|p| {
            json!({
                "from": p.from, "to": p.final_to,
                "wait_s": r1(p.wait_s),
                "journey_s": r1(p.done_s.unwrap_or(0.0) - p.arrive_s),
            })
        })
        .collect();
    // Motion: the car reaches 5 m/s only on runs longer than 25 m.
    let motion: Vec<Value> = [1u32, 3, 7, 10, 39]
        .iter()
        .map(|&n| {
            let d = n as f64 * 3.6;
            json!({
                "floors": n,
                "metres": r1(d),
                "seconds": r1(travel_time(d, spec.rated_speed_mps, spec.accel_mps2)),
                "peak_speed_mps": r1(peak_speed(d, spec.rated_speed_mps, spec.accel_mps2)),
            })
        })
        .collect();
    // Safety: the state machine refuses what would hurt someone.
    let h = 3.6;
    let mut car = Car::new(0, 0, h, all_floors(40));
    let mut refusals = Vec::new();
    car.apply(Event::OpenDoors, h).unwrap();
    while car.state != CarState::DoorsOpen {
        car.move_doors(true, &spec, 0.1).unwrap();
        if car.door >= 1.0 {
            car.apply(Event::DoorsFullyOpen, h).unwrap();
        }
    }
    let mut note = |what: &str, r: Result<(), String>| {
        refusals
            .push(json!({"attempt": what, "result": r.err().unwrap_or_else(|| "accepted".into())}));
    };
    note(
        "depart up with the doors open",
        car.apply(Event::Depart(Dir::Up), h)
            .map(|_| ())
            .map_err(|e| format!("{e:?}")),
    );
    note(
        "drive with the doors open",
        car.drive(36.0, 5.0, &spec, 0.1)
            .map(|_| ())
            .map_err(|e| format!("{e:?}")),
    );
    let mut boarded = 0;
    for pid in 0..21 {
        if car.board(pid, 75.0, &spec).is_ok() {
            boarded += 1;
        }
    }
    note(
        &format!("board a 22nd person after {boarded} of 75 kg"),
        car.board(99, 75.0, &spec).map_err(|e| format!("{e:?}")),
    );
    let mut heavy = Car::new(1, 0, h, all_floors(40));
    heavy.door = 1.0;
    heavy.state = CarState::DoorsOpen;
    for pid in 0..16 {
        heavy.board(pid, 95.0, &spec).unwrap();
    }
    note(
        "board a 17th person of 95 kg (1,520 kg inside)",
        heavy.board(16, 95.0, &spec).map_err(|e| format!("{e:?}")),
    );
    let mut off = Car::new(2, 0, h, all_floors(40));
    off.pos_m = 1.0;
    note(
        "open the doors 1 m above the lobby (between floors)",
        off.apply(Event::OpenDoors, h)
            .map(|_| ())
            .map_err(|e| format!("{e:?}")),
    );
    note(
        "arrive (car still idle)",
        Car::new(3, 0, h, all_floors(40))
            .apply(Event::Arrived, h)
            .map(|_| ())
            .map_err(|e| format!("{e:?}")),
    );
    // Energy: lobby to the top and back, empty, half and fully loaded.
    let mut energy = Vec::new();
    for load in [0.0, 800.0, 1600.0] {
        let (tu, du, ru) = run_energy(&spec, 0, 39, load);
        let (td, dd, rd) = run_energy(&spec, 39, 0, load);
        energy.push(json!({
            "load_kg": load,
            "up": {"seconds": tu, "kwh_drawn": du, "kwh_regenerated": ru},
            "down": {"seconds": td, "kwh_drawn": dd, "kwh_regenerated": rd},
            "round_trip_kwh_with_regen": r3(du + dd - ru - rd),
            "round_trip_kwh_resistor": r3(du + dd),
        }));
    }
    json!({
        "building": "40 floors of 3.6 m, one car: 21 persons / 1,600 kg, 5 m/s, 1 m/s2, doors open 1.8 s, close 2.6 s",
        "passengers": pax,
        "trace": trace,
        "door_cycles": sim.cars[0].door_cycles,
        "violations": sim.stats.violations,
        "motion": motion,
        "refusals": refusals,
        "energy": energy,
    })
}

// ----------------------------------------------------------------------
// Example 2: dispatch algorithms on the same traffic
// ----------------------------------------------------------------------

/// Example 2: five dispatch configurations on five traffic patterns, 30
/// minutes each, the same seeded passengers for every configuration.
pub fn dispatch_comparison() -> Value {
    let cfg = building();
    let rows: Vec<Value> = comparison()
        .iter()
        .map(|r| {
            let mut v = report_json(&r.report);
            v["pattern"] = json!(r.pattern.name());
            v["config"] = json!(r.config.name());
            v
        })
        .collect();
    let mut best = Vec::new();
    for p in Pattern::ALL {
        let runs: Vec<_> = comparison().iter().filter(|r| r.pattern == p).collect();
        let by = |f: &dyn Fn(&SimReport) -> f64| {
            runs.iter()
                .min_by(|a, b| f(&a.report).total_cmp(&f(&b.report)))
                .map(|r| r.config.name())
                .unwrap_or("")
        };
        best.push(json!({
            "pattern": p.name(),
            "rate_pct_per_5min": p.rate_pct_5min(),
            "lowest_avg_wait": by(&|r| r.wait_avg_s),
            "lowest_p95_wait": by(&|r| r.wait_p95_s),
            "lowest_avg_journey": by(&|r| r.journey_avg_s),
        }));
    }
    json!({
        "building": format!("{} floors, {} cars, {} people, seed {}", cfg.floors, cfg.cars, population(&cfg), SEED),
        "runs": rows,
        "best": best,
    })
}

// ----------------------------------------------------------------------
// Example 3: fairness (starvation and ageing) and parking
// ----------------------------------------------------------------------

/// Busy traffic between the lower floors of a 20-floor building and an
/// occasional caller at the top floor.
fn starvation_trips() -> Vec<Trip> {
    let mut rng = SplitMix64::new(77);
    let mut trips = Vec::new();
    let mut t = 0.0;
    while t < 1200.0 {
        t += rng.exp(4.0);
        let from = rng.below(6) as Floor;
        let mut to = rng.below(6) as Floor;
        if to == from {
            to = (from + 1) % 6;
        }
        trips.push(Trip {
            at_s: t,
            from,
            to,
            mass_kg: 75.0,
        });
    }
    for k in 0..4 {
        trips.push(Trip {
            at_s: 60.0 + 300.0 * k as f64,
            from: 19,
            to: 0,
            mass_kg: 75.0,
        });
    }
    trips.sort_by(|a, b| a.at_s.total_cmp(&b.at_s));
    trips
}

pub fn starvation_run(ageing: f64) -> Value {
    let cfg = SimConfig {
        start_floors: vec![0, 0],
        car_bank: vec![0, 0],
        cars: 2,
        ..one_car(20)
    };
    let mut sim = Sim::new(
        cfg,
        Box::new(GreedyNearest {
            ageing_s_per_s: ageing,
        }),
        starvation_trips(),
    );
    sim.run_all(4000.0);
    let top: Vec<f64> = sim
        .pax
        .iter()
        .filter(|p| p.from == 19)
        .map(|p| r1(p.wait_s))
        .collect();
    let r = sim.report();
    json!({
        "dispatcher": sim.dispatcher_name(),
        "top_floor_waits_s": top,
        "everyone_wait_avg_s": r.wait_avg_s,
        "everyone_wait_p95_s": r.wait_p95_s,
        "delivered": r.delivered,
        "passengers": r.passengers,
    })
}

/// The first two hours of the morning, cars starting where they were
/// left the night before.
fn parking_run(parking: Parking) -> Value {
    let cfg = SimConfig {
        parking,
        start_floors: vec![3, 9, 14, 19, 24, 29, 34, 38],
        ..building()
    };
    let morning: Vec<Segment> = day_profile()
        .into_iter()
        .filter(|s| s.start_s >= 6.0 * 3600.0 && s.end_s <= 8.0 * 3600.0)
        .map(|s| Segment {
            start_s: s.start_s - 6.0 * 3600.0,
            end_s: s.end_s - 6.0 * 3600.0,
            ..s
        })
        .collect();
    let trips = generate(&morning, population(&cfg), cfg.floors, SEED);
    let mut sim = Sim::new(cfg, Box::new(Etd::default()), trips);
    sim.run_all(3.0 * 3600.0);
    let lobby: Vec<f64> = sim
        .pax
        .iter()
        .filter(|p| p.from == 0 && p.done_s.is_some())
        .map(|p| p.wait_s)
        .collect();
    let lobby_avg = lobby.iter().sum::<f64>() / lobby.len().max(1) as f64;
    let r = sim.report();
    json!({
        "parking": format!("{parking:?}").to_lowercase(),
        "passengers": r.passengers,
        "wait_avg_s": r.wait_avg_s,
        "wait_p95_s": r.wait_p95_s,
        "lobby_wait_avg_s": r1(lobby_avg),
        "parking_moves": sim.stats.parking_moves,
        "kwh_regen": r.total_kwh_regen,
        "km_travelled": r.km_travelled,
    })
}

/// Example 3: a greedy "closest call first" dispatcher starves a far
/// floor while nearer calls keep coming; ageing fixes it. Then parking
/// idle cars: nowhere, at the lobby, or at the floors with the most
/// recent demand.
pub fn fairness_and_parking() -> Value {
    json!({
        "starvation": {
            "building": "20 floors, 2 cars; a call every 4 s on average between floors 0 to 5, and someone at floor 19 every 5 minutes",
            "runs": [starvation_run(0.0), starvation_run(1.0)],
        },
        "parking": {
            "building": "40 floors, 8 cars, 06:00 to 08:00 (the morning builds up), ETD, cars start the day spread over the tower",
            "runs": [parking_run(Parking::None), parking_run(Parking::Lobby), parking_run(Parking::Predicted)],
        },
    })
}

// ----------------------------------------------------------------------
// Example 4: failures inside the building
// ----------------------------------------------------------------------

fn lunch_sim(cfg: SimConfig, minutes: f64, seed: u64) -> Sim {
    let trips = pattern_trips(
        Pattern::Lunch,
        population(&cfg),
        cfg.floors,
        minutes * 60.0,
        seed,
    );
    Sim::new(cfg, Box::new(Etd::default()), trips)
}

fn rescue_name(r: Rescue) -> String {
    match r {
        Rescue::Levelling(f) => format!("levelling to floor {f}"),
        other => format!("{other:?}").to_lowercase(),
    }
}

pub fn breakdown() -> Value {
    let mut sim = lunch_sim(building(), 10.0, 21);
    sim.run_until(240.0);
    // The busiest moving car breaks down.
    let victim = (0..sim.cars.len())
        .filter(|&i| sim.cars[i].vel != 0.0)
        .max_by_key(|&i| (sim.cars[i].people(), i))
        .unwrap_or(0);
    let at = sim.now();
    let riders = sim.cars[victim].people();
    let floor_at = r1(sim.cars[victim].pos_m / sim.cfg.floor_h);
    let calls_before = sim.stats.reassigned_breakdown;
    sim.fail_car(victim, FaultKind::Drive);
    let reassigned = sim.stats.reassigned_breakdown - calls_before;
    let mut timeline = vec![json!({"t_s": r1(at), "rescue": "stopping"})];
    let mut last = sim.rescue_state(victim);
    while sim.now() < at + 120.0 {
        sim.step();
        let now = sim.rescue_state(victim);
        if now != last {
            timeline.push(json!({"t_s": r1(sim.now()), "rescue": rescue_name(now)}));
            last = now;
        }
        if now == Rescue::Parked {
            break;
        }
    }
    let parked_at = sim.now();
    sim.run_until(parked_at + 600.0);
    let repaired = sim.repair_car(victim);
    sim.run_all(3600.0);
    let r = sim.report();
    json!({
        "car": car_name(victim),
        "broke_down_at_s": r1(at),
        "between_floors": floor_at,
        "people_inside": riders,
        "calls_reassigned": reassigned,
        "rescue": timeline,
        "people_released": sim.stats.released,
        "repaired_after_10_min": repaired,
        "everyone_delivered": r.delivered == r.passengers,
        "duplicate_deliveries": sim.stats.duplicate_deliveries,
        "violations": r.violations,
    })
}

pub fn sensor(check: bool) -> Value {
    let cfg = SimConfig {
        sensor_check: check,
        ..building()
    };
    let mut sim = lunch_sim(cfg, 10.0, 22);
    sim.run_until(60.0);
    sim.sensor_fault(3, 0.0005);
    sim.run_all(3600.0);
    let c = &sim.cars[3];
    json!({
        "plausibility_check": check,
        "detected": sim.stats.sensor_faults_detected,
        "car_state_at_end": c.state.name(),
        "doors_opened_off_level": c.mislevel_openings,
        "worst_step_mm": r1(c.mislevel_max_m * 1000.0),
        "violations": sim.stats.violations,
        "first_violation": sim.stats.first_violations.first().cloned().unwrap_or_default(),
        "everyone_delivered": sim.stats.delivered == sim.stats.spawned,
    })
}

pub fn power(sequential: bool) -> Value {
    let cfg = SimConfig {
        sequential_power_return: sequential,
        ..building()
    };
    let mut sim = lunch_sim(cfg, 10.0, 23);
    sim.run_until(300.0);
    let inside = sim.cars.iter().map(|c| c.people()).sum::<u32>();
    sim.power_loss();
    let t0 = sim.now();
    let mut all_down = None;
    while sim.now() < t0 + 900.0 {
        sim.step();
        if let elevator_system::sim::Mode::Power {
            all_returned_at: Some(t),
            ..
        } = sim.mode
        {
            all_down = Some(t - t0);
            break;
        }
    }
    let trips = sim.stats.generator_trips;
    sim.run_until(t0 + 900.0);
    // People still shut in a car, not counting the one car that goes back
    // into service on the generator once every car is down.
    let service = match &sim.mode {
        elevator_system::sim::Mode::Power { service_car, .. } => *service_car,
        _ => None,
    };
    let still_inside = sim
        .cars
        .iter()
        .enumerate()
        .filter(|(i, _)| Some(*i) != service)
        .map(|(_, c)| c.people())
        .sum::<u32>();
    sim.run_until(t0 + 1200.0);
    sim.power_restored();
    let back = sim.now();
    sim.run_until(back + 60.0);
    sim.run_all(5400.0);
    json!({
        "cars_one_at_a_time": sequential,
        "people_inside_at_loss": inside,
        "generator_trips": trips,
        "all_cars_down_after_s": all_down.map(r1),
        "people_shut_in_after_15_min": still_inside,
        "violations": sim.stats.violations,
        "everyone_delivered_after_restore": sim.stats.delivered + sim.stats.evacuated == sim.stats.spawned,
    })
}

fn fire(fire_floor: Floor) -> Value {
    let mut sim = lunch_sim(building(), 10.0, 24);
    sim.run_until(300.0);
    let t0 = sim.now();
    sim.fire_alarm(fire_floor);
    let mut recalled = None;
    while sim.now() < t0 + 300.0 {
        sim.step();
        if let elevator_system::sim::Mode::Fire {
            all_recalled_at: Some(t),
            recall_floor,
            ..
        } = sim.mode
        {
            recalled = Some((t - t0, recall_floor));
            break;
        }
    }
    sim.run_until(t0 + 600.0);
    sim.fire_reset();
    let reset_at = sim.now();
    sim.run_until(reset_at + 60.0);
    let (secs, floor) = recalled.unwrap_or((-1.0, 255));
    json!({
        "fire_floor": fire_floor,
        "recall_floor": floor,
        "all_cars_recalled_after_s": r1(secs),
        "sent_to_stairs": sim.stats.evacuated,
        "doors_opened_on_fire_floor": sim.stats.first_violations.iter().filter(|v| v.contains("fire floor")).count(),
        "violations": sim.stats.violations,
        "back_in_normal_service": sim.mode_name() == "normal",
    })
}

/// Example 4: a car breaks down mid-trip; an encoder drifts (with and
/// without the plausibility check); mains power fails (cars brought down
/// one at a time on the generator, or all at once); fire recall (fire on
/// floor 12, then on the lobby).
pub fn failures() -> Value {
    json!({
        "breakdown": breakdown(),
        "sensor_fault": [sensor(true), sensor(false)],
        "power_loss": [power(true), power(false)],
        "fire_recall": [fire(12), fire(0)],
    })
}

// ----------------------------------------------------------------------
// Example 5: controller failover
// ----------------------------------------------------------------------

fn failover_json(label: &str, fc: FailoverConfig, r: &FailoverReport) -> Value {
    json!({
        "case": label,
        "ttl_s": fc.ttl_s,
        "fencing": fc.fencing,
        "grants": r.grants.iter().map(|(t, n, k)| json!({"t_s": t, "controller": n, "token": k})).collect::<Vec<_>>(),
        "leaderless_s": r.leaderless_s,
        "stale_commands_sent": r.stale_sent,
        "stale_refused": r.stale_refused,
        "stale_accepted": r.stale_accepted,
        "double_assigned_calls": r.double_assigned,
        "wasted_stops": r.wasted_stops,
        "passengers": r.passengers,
        "delivered": r.delivered,
        "duplicate_deliveries": r.duplicate_deliveries,
        "wait_max_s": r.wait_max_s,
        "violations": r.violations,
    })
}

/// Example 5: the primary controller crashes; pauses (with and without
/// fencing); loses the store for 1.5 s (short and normal lease). Then
/// the takeover gap for three lease lengths.
pub fn controller_failover() -> Value {
    let mut cases = Vec::new();
    let mut push = |label: &str, fc: FailoverConfig| {
        let r = run_failover(fc);
        cases.push(failover_json(label, fc, &r));
    };
    let pause = Failure::Pause {
        at_s: 200.0,
        for_s: 30.0,
    };
    let blip = Failure::Blip {
        at_s: 200.25,
        for_s: 1.5,
    };
    push("no failure", FailoverConfig::new(Failure::None));
    push(
        "primary crashes at 200 s",
        FailoverConfig::new(Failure::Crash { at_s: 200.0 }),
    );
    push(
        "primary pauses 30 s at 200 s, fencing on",
        FailoverConfig::new(pause),
    );
    push(
        "primary pauses 30 s at 200 s, fencing off",
        FailoverConfig {
            fencing: false,
            ..FailoverConfig::new(pause)
        },
    );
    push(
        "store unreachable 1.5 s, 1.2 s lease",
        FailoverConfig {
            ttl_s: 1.2,
            ..FailoverConfig::new(blip)
        },
    );
    push(
        "store unreachable 1.5 s, 3 s lease",
        FailoverConfig::new(blip),
    );
    let ttl: Vec<Value> = [1.2, 3.0, 10.0]
        .iter()
        .map(|&t| {
            let fc = FailoverConfig { ttl_s: t, ..FailoverConfig::new(Failure::Crash { at_s: 200.0 }) };
            let r = run_failover(fc);
            json!({"ttl_s": t, "takeover_at_s": r.grants.get(1).map(|g| g.0), "leaderless_s": r.leaderless_s, "wait_max_s": r.wait_max_s})
        })
        .collect();
    json!({
        "traffic": "10 minutes of lunchtime traffic, ETD, lease renewed every 1 s",
        "cases": cases,
        "lease_length_vs_crash_takeover": ttl,
    })
}

// ----------------------------------------------------------------------
// Example 6: many buildings, telemetry, maintenance and capacity
// ----------------------------------------------------------------------

fn telemetry_json(r: &TelemetryReport) -> Value {
    json!({
        "consumer": r.consumer,
        "events_produced": r.produced,
        "deliveries": r.delivered,
        "dropped_at_edge": r.dropped_at_edge,
        "true_door_cycles": r.true_door_cycles,
        "cloud_door_cycles": r.cloud_door_cycles,
        "status_went_back_in_time": r.status_regressions,
        "wrong_final_status": r.wrong_final_status,
    })
}

/// Example 6: the cloud side (2,000 buildings): partition keys, growing
/// the ingest tier, telemetry over a bad link, maintenance alerts; then
/// how many cars the tower needs.
pub fn fleet_and_capacity() -> Value {
    let fleet = Fleet::generate(2000, 64, 3);
    let spread = |k: KeyBy| {
        let p = fleet.partition_spread(k);
        let n = fleet.node_spread(k, 8);
        json!({"partition_max": p.max, "partition_mean": p.mean, "partition_skew": p.skew, "node_skew_8_nodes": n.skew})
    };
    let moves = moves_when_growing(&fleet, 4, 5);
    // Door cycles per car from the destination dispatch day.
    let dd_day = day_runs()
        .iter()
        .find(|d| d.config == Config::Dd)
        .expect("dd day");
    let cycles = dd_day.door_cycles_per_car.clone();
    let link = LinkConfig::default();
    let careful = run_telemetry(&cycles, link, Consumer::Careful);
    let naive = run_telemetry(&cycles, link, Consumer::Naive);
    let small_buffer = run_telemetry(
        &cycles,
        LinkConfig {
            edge_buffer: 500,
            ..link
        },
        Consumer::Careful,
    );
    let mean_cycles = cycles.iter().sum::<u64>() as f64 / cycles.len() as f64;
    let (alerts, attempts) = maintenance_alerts(&fleet, mean_cycles, 7, 5);
    // Capacity of the tower.
    let tower = building();
    let pop = population(&tower);
    let model = up_peak(&UpPeakInput::tower(), tower.cars as u32);
    let sim_hc5: Vec<Value> = comparison()
        .iter()
        .filter(|r| r.pattern == Pattern::HeavyUpPeak)
        .map(|r| json!({"config": r.config.name(), "hc5": r.report.hc5_peak}))
        .collect();
    let plans: Vec<Value> = [1560u32, pop, 4680]
        .iter()
        .map(|&p| {
            let banks: Vec<Value> = (1..=4)
                .map(|b| {
                    let plan = plan_tower(p, b, OFFICE);
                    json!({
                        "banks": b,
                        "total_cars": plan.total_cars(),
                        "groups": plan.groups.iter().map(|((lo, hi), g)| json!({
                            "floors": format!("{lo}-{hi}"),
                            "cars": g.as_ref().map(|r| r.cars),
                            "interval_s": g.as_ref().map(|r| r.interval_s),
                            "hc5_pct": g.as_ref().map(|r| round_to(100.0 * r.hc5 / (p as f64 * (hi - lo + 1) as f64 / 39.0), 1)),
                        })).collect::<Vec<_>>(),
                    })
                })
                .collect();
            json!({"population": p, "plans": banks})
        })
        .collect();
    // The cloud at 1x, 10x, 100x.
    let scale: Vec<Value> = [1_000u64, 10_000, 100_000]
        .iter()
        .map(|&b| {
            let cars = b * fleet.cars() / fleet.buildings.len() as u64;
            let eps = cars as f64 / EVENT_EVERY_S;
            let per_node = 5_000.0; // events/s one ingest node takes at 50% CPU (assumed)
            json!({
                "buildings": b,
                "cars": cars,
                "events_per_s": eps.round(),
                "ingest_nodes": ((eps / per_node).ceil() as u64).max(2),
                "gb_per_day_at_200_bytes": r1(eps * 86_400.0 * 200.0 / 1e9),
            })
        })
        .collect();
    json!({
        "fleet": {"buildings": fleet.buildings.len(), "cars": fleet.cars(), "partitions": fleet.partitions, "events_per_s": r1(fleet.events_per_s())},
        "key_by_building": spread(KeyBy::Building),
        "key_by_car": spread(KeyBy::Car),
        "grow_4_to_5_nodes_keys_moved": {"partition_table": moves.partition_table, "hash_mod_n": moves.mod_n},
        "telemetry_one_building_one_day": {
            "link": "5% duplicated, 10% up to 30 s late, offline 06:00 to 08:00 (stored and forwarded); car A breaks down at 14:00",
            "careful": telemetry_json(&careful),
            "naive": telemetry_json(&naive),
            "careful_with_500_event_edge_buffer": telemetry_json(&small_buffer),
        },
        "maintenance_alerts_7_days": {
            "door_cycles_per_car_per_day": mean_cycles.round(),
            "alerts": alerts.len(),
            "rule_firings": attempts,
            "alert_window_days": elevator_system::fleet::ALERT_DAYS,
            "service_every_door_cycles": elevator_system::fleet::SERVICE_EVERY_CYCLES,
        },
        "capacity": {
            "round_trip_model_8_cars": {
                "people_per_trip": model.people_per_trip,
                "probable_stops": model.probable_stops,
                "reversal_floor": model.reversal_floor,
                "rtt_s": model.rtt_s,
                "interval_s": model.interval_s,
                "hc5": model.hc5,
                "hc5_pct_of_population": model.hc5_pct(pop),
            },
            "simulated_hc5_heavy_up_peak": sim_hc5,
            "target": "12% of the population in 5 minutes and an interval of at most 30 s, at most 8 cars per bank",
            "plans": plans,
        },
        "cloud_scale": scale,
    })
}

// ----------------------------------------------------------------------
// The load test (deterministic part)
// ----------------------------------------------------------------------

/// The load test's deterministic part: a whole day for every
/// configuration, plus the hour-by-hour wait of the two best.
pub fn loadtest() -> Value {
    let rows: Vec<Value> = day_table()
        .iter()
        .map(|r| {
            json!({
                "config": r.config,
                "passengers": r.passengers,
                "delivered": r.delivered,
                "wait_avg_s": r.wait_avg_s,
                "wait_p95_s": r.wait_p95_s,
                "wait_p99_s": r.wait_p99_s,
                "long_wait_pct": r.long_wait_pct,
                "journey_avg_s": r.journey_avg_s,
                "hc5_peak": r.hc5_peak,
                "kwh_regen": r.kwh_regen,
                "kwh_no_regen": r.kwh_no_regen,
                "violations": r.violations,
                "morning_8_to_9_p95_s": r.morning_p95_s,
            })
        })
        .collect();
    let hourly: Vec<Value> = day_runs()
        .iter()
        .filter(|d| matches!(d.config, Config::Etd | Config::Dd))
        .map(|d| {
            json!({
                "config": d.config.name(),
                "hours": d.by_hour.iter().filter(|h| h.1 > 0).map(|h| json!({"hour": h.0, "passengers": h.1, "wait_avg_s": h.2, "wait_p95_s": h.3})).collect::<Vec<_>>(),
            })
        })
        .collect();
    let cfg = building();
    json!({
        "day": format!("{} floors, {} cars, {} people, a working day of {} segments, seed {}", cfg.floors, cfg.cars, population(&cfg), day_profile().len(), SEED),
        "rows": rows,
        "hourly": hourly,
    })
}
