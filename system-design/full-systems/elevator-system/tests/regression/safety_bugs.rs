//! Safety bugs that show only when two things go wrong at once, or at an
//! awkward moment: an alarm that is reset too early, an encoder that drifts
//! during a fire, a breakdown next to the fire floor. In all of them every
//! single failure was handled and the combination was not.
//!
//! Author: Animesh Kumar Dubey

use elevator_system::car::{Car, CarState, FaultKind, Floor, MAX_OFF_LEVEL_M};
use elevator_system::dispatch::{Collective, DestinationDispatch, Dispatcher, Etd};
use elevator_system::sim::{all_floors, Mode, Parking, PaxState, Rescue, Sim, SimConfig};
use elevator_system::traffic::Trip;

/// `cars` cars, all at the lobby.
fn config(cars: usize) -> SimConfig {
    SimConfig {
        cars,
        car_bank: vec![0; cars],
        start_floors: vec![0; cars],
        ..SimConfig::default()
    }
}

/// One car and one passenger who has boarded and rides from `from` to `to`;
/// `after` seconds after the doors closed.
fn riding(cars: usize, from: Floor, to: Floor, after: f64) -> Sim {
    let mut s = Sim::new(
        config(cars),
        Box::new(DestinationDispatch::default()),
        vec![],
    );
    s.add_pax(from, to, 75.0, true);
    while s.pax[0].state != PaxState::Riding || s.cars.iter().all(|c| c.vel == 0.0) {
        s.step();
        assert!(s.now() < 200.0);
    }
    let t = s.now() + after;
    s.run_until(t);
    assert_eq!(s.pax[0].state, PaxState::Riding);
    s
}

fn car_of_rider(s: &Sim) -> usize {
    s.pax[0].car.expect("riding")
}

fn run(s: &mut Sim, seconds: f64) {
    let t = s.now() + seconds;
    s.run_until(t);
}

fn assert_safe(s: &Sim) {
    assert_eq!(s.stats.violations, 0, "{:?}", s.stats.first_violations);
}

#[test]
fn regression_fire_reset_before_the_recall_is_over_locks_riders_in() {
    // The alarm had cleared the riders' floors and the reset made every car
    // brake where it was: nobody inside ever got a stop again.
    let mut s = riding(1, 0, 30, 4.0);
    s.fire_alarm(12);
    run(&mut s, 1.0);
    s.fire_reset();
    run(&mut s, 120.0);
    assert_eq!(s.pax[0].state, PaxState::Evacuated, "let out: {:?}", s.pax);
    assert!(s.cars[0].riders.is_empty());
    assert_eq!(s.mode, Mode::Normal);
    assert_eq!(s.cars[0].state, CarState::Idle);
    assert_safe(&s);
}

#[test]
fn regression_riders_in_a_car_that_stands_open_at_the_recall_floor_stay_inside() {
    // Riders were let out only at the moment the doors became fully open;
    // doors that were open when the alarm came never had that moment.
    let mut s = Sim::new(config(1), Box::new(DestinationDispatch::default()), vec![]);
    s.add_pax(0, 30, 75.0, true);
    while s.pax[0].state != PaxState::Riding {
        s.step();
    }
    assert_eq!(s.cars[0].door, 1.0);
    s.fire_alarm(12);
    run(&mut s, 5.0);
    assert_eq!(s.pax[0].state, PaxState::Evacuated);
    s.fire_reset();
    run(&mut s, 30.0);
    assert_eq!(s.cars[0].state, CarState::Idle);
    assert_safe(&s);
}

#[test]
fn regression_a_drifting_encoder_is_not_checked_during_a_fire_recall() {
    // The car believed it stood at the lobby, 0.1 to 0.3 m off, and opened
    // and closed its doors there for as long as the fire lasted.
    let mut s = riding(1, 0, 30, 14.0);
    s.sensor_fault(0, 0.005);
    s.fire_alarm(12);
    run(&mut s, 300.0);
    assert_eq!(s.pax[0].state, PaxState::Evacuated);
    assert_eq!(s.stats.sensor_faults_detected, 1);
    assert_eq!(s.rescue_state(0), Rescue::Parked);
    assert_safe(&s);
}

#[test]
fn regression_a_drifting_encoder_is_not_checked_on_the_generator() {
    let mut s = riding(1, 0, 30, 14.0);
    s.sensor_fault(0, 0.005);
    s.power_loss();
    for _ in 0..3000 {
        let (pos, vel) = (s.cars[0].pos_m, s.cars[0].vel.abs());
        s.step();
        // The step in which the fault is found is one step, too.
        let most = (vel + s.cfg.spec.accel_mps2 * s.cfg.dt) * s.cfg.dt;
        let moved = (s.cars[0].pos_m - pos).abs();
        assert!(moved <= most + 1e-9, "moved {moved} m from {vel} m/s");
    }
    assert!(s.cars[0].riders.is_empty(), "the rescue let them out");
    assert_eq!(s.stats.sensor_faults_detected, 1);
    assert_safe(&s);
    // Power alone does not repair the encoder.
    s.power_restored();
    run(&mut s, 60.0);
    assert_eq!(s.cars[0].state, CarState::OutOfService);
}

#[test]
fn regression_a_car_that_brakes_past_a_switch_is_not_checked_there() {
    // The power fails while a drifting car comes down: it brakes past the
    // terminal switch, and later drives on toward a lobby that its encoder
    // sees too low. Every moment of the way down is tried; `flicker`: the
    // power comes back at once and fails again when the car has stopped.
    for n in 0..640 {
        let (fire, flicker) = (n % 2 == 0, n / 2 % 2 == 0);
        let (start, tick) = (1 + (n / 4 / 40) as Floor, n / 4 % 40);
        let mut cfg = config(1);
        cfg.start_floors = vec![start];
        let mut s = Sim::new(cfg, Box::new(DestinationDispatch::default()), vec![]);
        s.sensor_fault(0, 0.01);
        if fire {
            s.fire_alarm(20);
        } else {
            s.press_car_call(0, 0);
        }
        run(&mut s, tick as f64 * 0.1);
        s.power_loss();
        if flicker {
            s.power_restored();
            while s.cars[0].vel < 0.0 {
                s.step();
            }
            s.power_loss();
        }
        run(&mut s, 120.0);
        let broken = &s.stats.first_violations;
        assert!(
            broken.is_empty(),
            "fire {fire}, flicker {flicker}, from {start}, {tick} steps: {broken:?}"
        );
        assert_eq!(s.cars[0].vel, 0.0);
    }
}

#[test]
fn regression_a_check_wider_than_the_rule_lets_a_slow_drift_through() {
    // The check accepted 30 mm, the rule allows 20: a slow drift passed
    // through the gap floor by floor and the doors opened in it.
    for per_m in [0.00005, 0.0001, 0.0005, -0.0005, 0.005] {
        for seed in 0..12 {
            let mut trips = Vec::new();
            for k in 0..120u64 {
                let from = ((seed * 7 + k * 13) % 40) as Floor;
                let to = ((seed * 11 + k * 17 + 1) % 40) as Floor;
                if from != to {
                    trips.push(Trip {
                        at_s: k as f64 * 10.0,
                        from,
                        to,
                        mass_kg: 75.0,
                    });
                }
            }
            let n = trips.len() as u64;
            let mut s = Sim::new(config(2), Box::new(Etd::default()), trips);
            s.sensor_fault(0, per_m);
            s.run_all(9_000.0);
            assert_eq!(s.stats.delivered, n, "drift {per_m} seed {seed}");
            assert!(
                s.cars[0].mislevel_max_m <= MAX_OFF_LEVEL_M,
                "drift {per_m} seed {seed}"
            );
            assert_safe(&s);
        }
    }
}

#[test]
fn regression_a_rescue_opens_the_doors_on_the_fire_floor() {
    // Broken down before the alarm, or during the recall; the nearest floor
    // is the one on fire.
    for alarm_first in [false, true] {
        for delay in [0.0, 1.0, 3.0, 6.0, 8.0, 9.0, 10.0] {
            let probe = {
                let mut s = riding(1, 0, 30, 5.0);
                s.fail_car(0, FaultKind::Drive);
                run(&mut s, 60.0);
                (s.cars[0].pos_m / s.cfg.floor_h).round() as Floor
            };
            let mut s = riding(1, 0, 30, 5.0);
            if alarm_first {
                s.fire_alarm(probe);
                run(&mut s, delay / 10.0);
                s.fail_car(0, FaultKind::Drive);
            } else {
                s.fail_car(0, FaultKind::Drive);
                run(&mut s, delay);
                s.fire_alarm(probe);
            }
            run(&mut s, 120.0);
            assert_safe(&s);
            assert!(s.cars[0].riders.is_empty(), "delay {delay}");
            assert_eq!(s.pax[0].state, PaxState::Evacuated, "delay {delay}");
        }
    }
}

#[test]
fn regression_people_rescued_during_a_fire_are_told_to_wait_for_a_lift() {
    let mut s = riding(2, 0, 30, 5.0);
    let i = car_of_rider(&s);
    s.fire_alarm(35);
    s.fail_car(i, FaultKind::Drive);
    run(&mut s, 60.0);
    assert_eq!(s.pax[0].state, PaxState::Evacuated);
    assert_eq!((s.in_flight(), s.unassigned_requests()), (0, 0));
}

#[test]
fn regression_a_car_repaired_during_a_fire_takes_calls_on_the_fire_floor() {
    let mut s = Sim::new(config(2), Box::new(DestinationDispatch::default()), vec![]);
    s.fail_car(1, FaultKind::Drive);
    run(&mut s, 30.0);
    s.fire_alarm(12);
    assert!(!s.repair_car(1), "not while the recall runs");
    assert!(!s.press_car_call(1, 12) && !s.press_car_call(0, 12));
    run(&mut s, 60.0);
    s.fire_reset();
    run(&mut s, 30.0);
    assert!(s.repair_car(1), "after the reset it can be repaired");
    assert_safe(&s);
}

#[test]
fn regression_a_power_loss_puts_a_broken_car_back_in_service() {
    // The power fault overwrote the car's own fault, and mains power coming
    // back cleared the power fault.
    let mut s = riding(3, 0, 30, 5.0);
    let broken = car_of_rider(&s);
    s.fail_car(broken, FaultKind::Drive);
    run(&mut s, 1.0);
    s.power_loss();
    run(&mut s, 120.0);
    assert_eq!(
        s.rescue_state(broken),
        Rescue::Parked,
        "its rescue went on, on the generator"
    );
    let Mode::Power { service_car, .. } = s.mode.clone() else {
        panic!("power mode expected");
    };
    assert!(service_car.is_some_and(|c| c != broken));
    s.power_restored();
    run(&mut s, 60.0);
    assert_eq!(s.cars[broken].fault, Some(FaultKind::Drive));
    assert_eq!(s.cars[broken].state, CarState::OutOfService);
    assert_eq!(s.pax[0].state, PaxState::Delivered, "by another car");
    assert!(s.repair_car(broken));
    assert_safe(&s);
}

#[test]
fn a_power_loss_with_every_car_broken_waits_for_repairs() {
    let mut s = Sim::new(config(2), Box::new(DestinationDispatch::default()), vec![]);
    s.fail_car(0, FaultKind::Drive);
    s.fail_car(1, FaultKind::Drive);
    s.power_loss();
    run(&mut s, 100.0);
    assert!(matches!(
        s.mode,
        Mode::Power {
            service_car: None,
            ..
        }
    ));
    s.power_restored();
    run(&mut s, 1.0);
    assert!(s.repair_car(0) && s.repair_car(1));
}

#[test]
fn when_the_service_car_breaks_down_another_one_takes_over_on_the_generator() {
    let mut s = Sim::new(config(3), Box::new(DestinationDispatch::default()), vec![]);
    s.power_loss();
    run(&mut s, 60.0);
    let service = |s: &Sim| match s.mode {
        Mode::Power { service_car, .. } => service_car,
        _ => None,
    };
    let first = service(&s).expect("a service car");
    s.fail_car(first, FaultKind::Drive);
    s.add_pax(0, 9, 75.0, true);
    run(&mut s, 60.0);
    assert!(service(&s).is_some_and(|c| c != first));
    assert_eq!(s.pax[0].state, PaxState::Delivered);
    assert_safe(&s);
}

#[test]
fn a_fire_during_a_power_loss_recalls_the_cars_one_at_a_time_on_the_generator() {
    let mut s = riding(4, 0, 30, 8.0);
    s.power_loss();
    run(&mut s, 3.0);
    s.fire_alarm(0); // the lobby burns: everybody to floor 2
    let mut most_moving = 0;
    let mut recalled = None;
    for _ in 0..4_000 {
        s.step();
        let moving = s.cars.iter().filter(|c| c.vel != 0.0).count();
        if s.now() > 25.0 {
            most_moving = most_moving.max(moving);
        }
        if let Mode::Fire {
            all_recalled_at: Some(t),
            recall_floor,
            ..
        } = s.mode
        {
            recalled = Some((t, recall_floor));
            break;
        }
    }
    assert!(recalled.is_some_and(|(_, f)| f == 2), "{recalled:?}");
    assert_eq!(most_moving, 1, "the generator carries one car at a time");
    assert_eq!(s.pax[0].state, PaxState::Evacuated);
    // The alarm is reset, the mains are still out: back to power mode.
    s.fire_reset();
    run(&mut s, 200.0);
    assert!(matches!(
        s.mode,
        Mode::Power {
            service_car: Some(_),
            ..
        }
    ));
    s.power_restored();
    run(&mut s, 30.0);
    assert!(s.cars.iter().all(|c| c.state == CarState::Idle));
    assert_safe(&s);
}

#[test]
fn a_power_loss_during_a_fire_does_not_stop_the_recall() {
    let mut s = riding(3, 0, 30, 8.0);
    s.fire_alarm(12);
    run(&mut s, 1.0);
    s.power_loss();
    s.power_loss(); // already out: nothing changes
    run(&mut s, 5.0);
    assert!(s.cars.iter().all(|c| c.vel == 0.0), "no power yet");
    run(&mut s, 120.0);
    assert_eq!(s.pax[0].state, PaxState::Evacuated);
    s.power_restored();
    s.fire_reset();
    run(&mut s, 60.0);
    assert_eq!(s.mode, Mode::Normal);
    assert_safe(&s);
}

#[test]
fn regression_somebody_too_heavy_for_the_car_keeps_it_at_their_floor() {
    // Refused by weight, they pressed the button again, and the car opened
    // for the same call again and again with everyone else inside.
    let mut trips: Vec<Trip> = (0..8)
        .map(|_| Trip {
            at_s: 0.0,
            from: 10,
            to: 0,
            mass_kg: 190.0,
        })
        .collect();
    trips.push(Trip {
        at_s: 0.0,
        from: 6,
        to: 0,
        mass_kg: 150.0,
    });
    for d in [
        Box::new(Collective) as Box<dyn Dispatcher>,
        Box::new(Etd::default()),
    ] {
        let mut s = Sim::new(config(1), d, trips.clone());
        s.run_all(1_200.0);
        assert_eq!(s.stats.delivered, 9, "{}", s.dispatcher_name());
        assert_safe(&s);
    }
}

#[test]
fn regression_people_on_the_landing_are_forgotten_when_the_open_car_breaks_down() {
    // The car had answered their call, so no call was left to reassign.
    let trips: Vec<Trip> = (0..5)
        .map(|_| Trip {
            at_s: 0.0,
            from: 0,
            to: 9,
            mass_kg: 75.0,
        })
        .collect();
    let mut s = Sim::new(config(2), Box::new(Etd::default()), trips);
    let i = loop {
        s.step();
        let opening = |c: &Car| c.state == CarState::DoorsOpening;
        if let Some(i) = s.cars.iter().position(opening) {
            break i;
        }
    };
    assert!(s.cars[i].riders.is_empty());
    s.fail_car(i, FaultKind::Drive);
    s.run_all(600.0);
    assert_eq!(s.stats.delivered, 5);
}

#[test]
fn regression_people_rescued_in_another_zone_wait_for_a_car_that_never_comes() {
    // A high-rise car stopped at floor 9, where only the low-rise bank
    // stops; nobody there could take its riders to floor 30 directly.
    let mut s = Sim::new(
        SimConfig::default().zoned(),
        Box::new(Etd::default()),
        vec![Trip {
            at_s: 0.0,
            from: 0,
            to: 30,
            mass_kg: 75.0,
        }],
    );
    while s.cars.iter().all(|c| c.pos_m < 28.0) {
        s.step();
    }
    let i = car_of_rider(&s);
    s.fail_car(i, FaultKind::Drive);
    s.run_all(900.0);
    assert_eq!(s.stats.delivered, 1, "{:?}", s.pax[0]);
    assert_eq!(s.stats.transfers, 1, "through the lobby");
}

#[test]
fn regression_a_recall_floor_just_ahead_stops_the_car_dead() {
    // Too close to brake for, the recall floor still became the target, and
    // the car went from full speed to a crawl in a tenth of a second.
    for tenths in 0..40 {
        let mut s = riding(1, 39, 1, 24.5 + tenths as f64 / 10.0);
        s.fire_alarm(0); // recall to floor 2
        for _ in 0..600 {
            let before = s.cars[0].vel;
            s.step();
            let change = (s.cars[0].vel - before).abs();
            assert!(change < 0.35, "{before} to {} m/s", s.cars[0].vel);
        }
        assert_eq!(s.pax[0].state, PaxState::Evacuated);
        assert_safe(&s);
    }
}

/// Thousands of small accidents: calls, fire alarms and resets, power cuts,
/// breakdowns, drifting encoders, controllers that come and go and doors
/// that are pushed open again, in random order and at random moments.
#[test]
fn random_faults_break_no_safety_rule_lock_nobody_in_and_lose_no_call() {
    for seed in 0..400u64 {
        let mut r = elevator_system::rng::SplitMix64::new(seed);
        let mut below = |n: u64| r.next_u64() % n;
        let floors = [3u8, 6, 12, 40][below(4) as usize];
        let cars = 1 + below(4) as usize;
        let cfg = SimConfig {
            floors,
            zones: vec![all_floors(floors)],
            parking: [Parking::None, Parking::Lobby, Parking::Predicted][below(3) as usize],
            ..config(cars)
        };
        let d: Box<dyn Dispatcher> = match below(3) {
            0 => Box::new(Collective),
            1 => Box::new(Etd::default()),
            _ => Box::new(DestinationDispatch::default()),
        };
        let mut s = Sim::new(cfg, d, vec![]);
        let keyed = s.destination_entry();
        let mut token = 1;
        for _ in 0..40 {
            let fire = matches!(s.mode, Mode::Fire { .. });
            let car = below(cars as u64) as usize;
            let floor = below(floors as u64) as Floor;
            match below(16) {
                0..=5 if !fire => {
                    let to = below(floors as u64) as Floor;
                    if to != floor {
                        s.add_pax(floor, to, 20.0 + below(231) as f64, keyed);
                    }
                }
                6 => {
                    s.press_car_call(car, floor);
                }
                7 | 8 => {
                    if let Mode::Fire {
                        resetting: false, ..
                    } = s.mode
                    {
                        s.fire_reset();
                    } else {
                        s.fire_alarm(floor);
                    }
                }
                9 => s.power_loss(),
                10 => {
                    if matches!(s.mode, Mode::Power { .. }) {
                        s.power_restored();
                    }
                }
                11 if s.cars[car].state != CarState::OutOfService => {
                    s.fail_car(car, FaultKind::Drive);
                }
                12 => s.sensor_fault(car, below(11) as f64 / 1000.0),
                13 => {
                    s.repair_car(car);
                }
                14 => {
                    if s.leader_token.take().is_none() {
                        token += 1;
                        s.announce_token(token);
                        s.leader_token = Some(token);
                    }
                }
                _ => {
                    let c = &mut s.cars[car];
                    if c.state == CarState::DoorsClosing && c.door > 0.0 {
                        c.door = (c.door + 0.4).min(0.95);
                    }
                }
            }
            let t = s.now() + 0.1 * (1 + below(200)) as f64;
            s.run_until(t);
        }
        // Everything is put right again: then everybody arrives.
        s.power_restored();
        s.fire_reset();
        token += 1;
        s.announce_token(token);
        s.leader_token = Some(token);
        let mut settled = false;
        for _ in 0..200 {
            run(&mut s, 60.0);
            for i in 0..cars {
                s.repair_car(i);
            }
            if s.in_flight() == 0 && s.mode == Mode::Normal && s.hall_calls_on().is_empty() {
                settled = true;
                break;
            }
        }
        assert!(
            settled,
            "seed {seed}: {} people left, {:?}",
            s.in_flight(),
            s.mode
        );
        assert!(s.cars.iter().all(|c| c.riders.is_empty()), "seed {seed}");
        assert_eq!(s.stats.duplicate_deliveries, 0, "seed {seed}");
        assert_eq!(
            s.stats.violations, 0,
            "seed {seed}: {:?}",
            s.stats.first_violations
        );
    }
}
