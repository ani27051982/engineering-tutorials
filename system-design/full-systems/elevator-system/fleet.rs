//! Many buildings, one cloud service.
//!
//! Each building keeps its own group controller (pair) on site: dispatch
//! must keep working when the internet does not. The cloud only watches:
//! it takes in telemetry from every car, shows status, and raises
//! maintenance alerts. That split is the main partitioning decision of
//! the system: **real-time control is partitioned by building and stays
//! at the edge; the cloud is partitioned by key for ingestion.**
//!
//! This module models the cloud side:
//!
//! * [`Fleet`]: buildings of very different sizes, telemetry keyed into a
//!   fixed number of partitions that are spread over ingest nodes.
//!   Keying by building makes a 100-car campus a hot partition; keying by
//!   (building, car) spreads it. Adding a node moves only the partitions
//!   it takes over, while `hash mod nodes` would move most keys.
//! * [`run_telemetry`]: one building's cars send numbered events with
//!   cumulative counters over an unreliable link (duplicates, reordering,
//!   an outage during which the edge stores and forwards). The careful
//!   consumer (apply only newer sequence numbers, read counters as
//!   totals) ends exactly right; the naive one (add every message, last
//!   arrival wins) double counts and shows stale status.
//! * [`maintenance_alerts`]: door cycles since the last service, projected
//!   forward at each car's own rate, raise one alert per car when service
//!   falls due within two weeks.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::{mix, round_to, SplitMix64};
use std::collections::BTreeMap;

// ----------------------------------------------------------------------
// Partitioning
// ----------------------------------------------------------------------

/// One building in the fleet.
#[derive(Debug, Clone, PartialEq)]
pub struct Building {
    /// Id.
    pub id: u32,
    /// Cars.
    pub cars: u32,
}

/// How telemetry is keyed into partitions.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KeyBy {
    /// One key per building (keeps a building's events in one ordered
    /// stream).
    Building,
    /// One key per car (spreads big sites; order is kept per car, which is
    /// all the consumer needs).
    Car,
}

/// The fleet and its ingest layout.
#[derive(Debug, Clone, PartialEq)]
pub struct Fleet {
    /// Buildings.
    pub buildings: Vec<Building>,
    /// Fixed number of partitions.
    pub partitions: u32,
}

/// Load spread over partitions or nodes.
#[derive(Debug, Clone, PartialEq)]
pub struct Spread {
    /// Busiest one, events per second.
    pub max: f64,
    /// Mean, events per second.
    pub mean: f64,
    /// max / mean.
    pub skew: f64,
}

fn spread(loads: &[f64]) -> Spread {
    let max = loads.iter().cloned().fold(0.0, f64::max);
    let mean = loads.iter().sum::<f64>() / loads.len() as f64;
    Spread {
        max: round_to(max, 1),
        mean: round_to(mean, 1),
        skew: round_to(max / mean, 2),
    }
}

/// Seconds between status events from one car.
pub const EVENT_EVERY_S: f64 = 10.0;

impl Fleet {
    /// `n` buildings: most have 2 to 8 cars, one in fifty is a big site
    /// with 20 to 40 cars, and one in a thousand is a campus with 100.
    pub fn generate(n: u32, partitions: u32, seed: u64) -> Fleet {
        let mut rng = SplitMix64::new(seed);
        let buildings = (0..n)
            .map(|id| {
                let cars = if id % 1000 == 999 {
                    100
                } else if rng.chance(0.02) {
                    20 + rng.below(21) as u32
                } else {
                    2 + rng.below(7) as u32
                };
                Building { id, cars }
            })
            .collect();
        Fleet {
            buildings,
            partitions,
        }
    }

    /// Cars in the fleet.
    pub fn cars(&self) -> u64 {
        self.buildings.iter().map(|b| b.cars as u64).sum()
    }

    /// Telemetry events per second for the whole fleet.
    pub fn events_per_s(&self) -> f64 {
        self.cars() as f64 / EVENT_EVERY_S
    }

    /// Partition of a key.
    pub fn partition(&self, building: u32, car: Option<u32>) -> u32 {
        let key = match car {
            None => mix(building as u64 + 1),
            Some(c) => mix(((building as u64) << 16 | c as u64) + 1),
        };
        (key % self.partitions as u64) as u32
    }

    /// Events per second landing on each partition.
    pub fn partition_loads(&self, key: KeyBy) -> Vec<f64> {
        let mut loads = vec![0.0; self.partitions as usize];
        for b in &self.buildings {
            for c in 0..b.cars {
                let p = match key {
                    KeyBy::Building => self.partition(b.id, None),
                    KeyBy::Car => self.partition(b.id, Some(c)),
                };
                loads[p as usize] += 1.0 / EVENT_EVERY_S;
            }
        }
        loads
    }

    /// Spread over partitions.
    pub fn partition_spread(&self, key: KeyBy) -> Spread {
        spread(&self.partition_loads(key))
    }

    /// Spread over `nodes` ingest nodes (partitions dealt round-robin).
    pub fn node_spread(&self, key: KeyBy, nodes: u32) -> Spread {
        let table = partition_table(self.partitions, nodes);
        let mut loads = vec![0.0; nodes as usize];
        for (p, l) in self.partition_loads(key).iter().enumerate() {
            loads[table[p] as usize] += l;
        }
        spread(&loads)
    }
}

/// Owner of every partition when `partitions` are spread over `nodes`
/// by moving whole partitions, the way Kafka-style logs or Cassandra
/// vnodes do. Nodes are added one at a time; each new node takes
/// partitions from the busiest nodes until it has its share, so only the
/// partitions it takes move and every node ends within one partition of
/// the others.
pub fn partition_table(partitions: u32, nodes: u32) -> Vec<u32> {
    let mut owner = vec![0u32; partitions as usize];
    for n in 1..nodes {
        let share = partitions / (n + 1);
        for _ in 0..share {
            let mut count = vec![0u32; n as usize];
            for &o in &owner {
                if o < n {
                    count[o as usize] += 1;
                }
            }
            let busiest = (0..n)
                .max_by_key(|&k| (count[k as usize], std::cmp::Reverse(k)))
                .unwrap_or(0);
            let p = owner.iter().rposition(|&o| o == busiest).unwrap_or(0);
            owner[p] = n;
        }
    }
    owner
}

/// Node that owns partition `p` (see [`partition_table`]).
pub fn assign(p: u32, partitions: u32, nodes: u32) -> u32 {
    partition_table(partitions, nodes)[p as usize]
}

/// Share of keys that change node when going from `from` to `to` nodes.
#[derive(Debug, Clone, PartialEq)]
pub struct Moves {
    /// With the stable partition table.
    pub partition_table: f64,
    /// With `hash(key) mod nodes`.
    pub mod_n: f64,
}

/// Compare key movement when the ingest tier grows.
pub fn moves_when_growing(fleet: &Fleet, from: u32, to: u32) -> Moves {
    let (before, after) = (
        partition_table(fleet.partitions, from),
        partition_table(fleet.partitions, to),
    );
    let (mut moved_table, mut moved_mod, mut total) = (0u64, 0u64, 0u64);
    for b in &fleet.buildings {
        for c in 0..b.cars {
            let p = fleet.partition(b.id, Some(c));
            if before[p as usize] != after[p as usize] {
                moved_table += 1;
            }
            let h = mix(((b.id as u64) << 16 | c as u64) + 1);
            if h % from as u64 != h % to as u64 {
                moved_mod += 1;
            }
            total += 1;
        }
    }
    Moves {
        partition_table: round_to(moved_table as f64 / total as f64, 3),
        mod_n: round_to(moved_mod as f64 / total as f64, 3),
    }
}

// ----------------------------------------------------------------------
// Telemetry: an unreliable link and two consumers
// ----------------------------------------------------------------------

/// One telemetry event from one car.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Event {
    /// Car.
    pub car: u32,
    /// Per-car sequence number, from 1.
    pub seq: u64,
    /// When it was produced, s.
    pub at_s: f64,
    /// Door cycles since the counter was installed (cumulative).
    pub door_cycles: u64,
    /// Door cycles since the previous event (what a naive design sends).
    pub door_delta: u64,
    /// Car in service at that moment.
    pub in_service: bool,
}

/// The link and the edge buffer.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LinkConfig {
    /// Probability an event is delivered twice.
    pub duplicate: f64,
    /// Probability an event is held back and delivered late.
    pub delay: f64,
    /// Outage of the building's internet link: (start s, end s).
    pub outage: (f64, f64),
    /// Events the edge controller can store while the link is down.
    pub edge_buffer: usize,
    /// Seed.
    pub seed: u64,
}

impl Default for LinkConfig {
    fn default() -> Self {
        LinkConfig {
            duplicate: 0.05,
            delay: 0.10,
            outage: (6.0 * 3600.0, 8.0 * 3600.0),
            edge_buffer: 10_000,
            seed: 11,
        }
    }
}

/// What the cloud believes about one car.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct CarRecord {
    /// Highest sequence number applied.
    pub last_seq: u64,
    /// Door cycles.
    pub door_cycles: u64,
    /// In service.
    pub in_service: bool,
    /// Time of the event behind `in_service`.
    pub status_at_s: f64,
}

/// How the cloud consumes telemetry.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Consumer {
    /// Apply only a newer sequence number; take counters as totals.
    Careful,
    /// Add every delta; the last message to arrive sets the status.
    Naive,
}

impl Consumer {
    fn apply(self, r: &mut CarRecord, e: &Event) -> bool {
        match self {
            Consumer::Careful => {
                if e.seq <= r.last_seq {
                    return false; // duplicate or older: already reflected
                }
                r.last_seq = e.seq;
                r.door_cycles = e.door_cycles;
                r.in_service = e.in_service;
                r.status_at_s = e.at_s;
                true
            }
            Consumer::Naive => {
                let regressed = e.at_s < r.status_at_s;
                r.last_seq = r.last_seq.max(e.seq);
                r.door_cycles += e.door_delta;
                r.in_service = e.in_service;
                r.status_at_s = e.at_s;
                !regressed
            }
        }
    }
}

/// Result of a telemetry day.
#[derive(Debug, Clone, PartialEq)]
pub struct TelemetryReport {
    /// Consumer.
    pub consumer: &'static str,
    /// Events produced.
    pub produced: u64,
    /// Deliveries (with duplicates and late ones).
    pub delivered: u64,
    /// Events lost because the edge buffer overflowed during the outage.
    pub dropped_at_edge: u64,
    /// True door cycles, all cars.
    pub true_door_cycles: u64,
    /// What the cloud ended with.
    pub cloud_door_cycles: u64,
    /// Times the shown status went back in time.
    pub status_regressions: u64,
    /// Cars whose final shown status is wrong.
    pub wrong_final_status: u64,
}

/// A day of telemetry from `cars` cars, each doing `cycles_per_day` door
/// cycles (from the simulation), sent every [`EVENT_EVERY_S`] seconds.
/// Car 0 breaks down at 14:00 and is still out of service at midnight.
pub fn run_telemetry(cars_cycles: &[u64], link: LinkConfig, consumer: Consumer) -> TelemetryReport {
    let mut rng = SplitMix64::new(link.seed);
    // Produce.
    let steps = (86_400.0 / EVENT_EVERY_S) as u64;
    let mut produced = Vec::new();
    let mut totals = vec![0u64; cars_cycles.len()];
    for s in 1..=steps {
        let at = s as f64 * EVENT_EVERY_S;
        for (c, &per_day) in cars_cycles.iter().enumerate() {
            // Spread the day's cycles evenly, carrying the remainder.
            let target = per_day * s / steps;
            let delta = target - totals[c];
            totals[c] = target;
            let in_service = !(c == 0 && at >= 14.0 * 3600.0);
            produced.push(Event {
                car: c as u32,
                seq: s,
                at_s: at,
                door_cycles: target,
                door_delta: delta,
                in_service,
            });
        }
    }
    // Ship over the link: outage with store and forward, duplicates,
    // late deliveries.
    let mut wire: Vec<(f64, u64, Event)> = Vec::new(); // (arrival, tiebreak, event)
    let mut edge: std::collections::VecDeque<Event> = std::collections::VecDeque::new();
    let mut dropped = 0u64;
    let mut order = 0u64;
    let (o0, o1) = link.outage;
    for e in &produced {
        if e.at_s >= o0 && e.at_s < o1 {
            if edge.len() == link.edge_buffer {
                edge.pop_front(); // oldest goes; totals survive in later events
                dropped += 1;
            }
            edge.push_back(*e);
            continue;
        }
        let mut send =
            |ev: Event, at: f64, wire: &mut Vec<(f64, u64, Event)>, rng: &mut SplitMix64| {
                let late = if rng.chance(link.delay) {
                    EVENT_EVERY_S * (1 + rng.below(3)) as f64
                } else {
                    0.0
                };
                order += 1;
                wire.push((at + late, order, ev));
                if rng.chance(link.duplicate) {
                    order += 1;
                    wire.push((at + late + 1.0, order, ev));
                }
            };
        while let Some(b) = edge.pop_front() {
            send(b, o1, &mut wire, &mut rng); // flushed when the link is back
        }
        send(*e, e.at_s, &mut wire, &mut rng);
    }
    wire.sort_by(|a, b| a.0.total_cmp(&b.0).then(a.1.cmp(&b.1)));
    // Consume.
    let mut records = vec![
        CarRecord {
            in_service: true,
            ..CarRecord::default()
        };
        cars_cycles.len()
    ];
    let mut regressions = 0;
    for (_, _, e) in &wire {
        let r = &mut records[e.car as usize];
        if !consumer.apply(r, e) && consumer == Consumer::Naive {
            regressions += 1;
        }
    }
    TelemetryReport {
        consumer: match consumer {
            Consumer::Careful => "careful (sequence numbers, cumulative counters)",
            Consumer::Naive => "naive (add deltas, last arrival wins)",
        },
        produced: produced.len() as u64,
        delivered: wire.len() as u64,
        dropped_at_edge: dropped,
        true_door_cycles: cars_cycles.iter().sum(),
        cloud_door_cycles: records.iter().map(|r| r.door_cycles).sum(),
        status_regressions: regressions,
        wrong_final_status: records
            .iter()
            .enumerate()
            .filter(|(c, r)| r.in_service != (*c != 0))
            .count() as u64,
    }
}

// ----------------------------------------------------------------------
// Predictive maintenance
// ----------------------------------------------------------------------

/// Door cycles between door operator services (a planning figure for
/// this model; real intervals come from the maker and the duty).
pub const SERVICE_EVERY_CYCLES: u64 = 250_000;
/// Alert when service falls due within this many days.
pub const ALERT_DAYS: f64 = 14.0;

/// One maintenance alert.
#[derive(Debug, Clone, PartialEq)]
pub struct Alert {
    /// Building.
    pub building: u32,
    /// Car.
    pub car: u32,
    /// Days until the service is due at the current rate.
    pub due_in_days: f64,
}

/// Alerts over the fleet after `days` days of telemetry. Each car starts
/// at a random point of its service interval and runs at a rate around
/// `base_cycles_per_day` (busier in bigger buildings). An alert is raised
/// once per car per interval: the alert store is keyed by (building,
/// car, interval number), so replays and duplicates do not repeat it.
pub fn maintenance_alerts(
    fleet: &Fleet,
    base_cycles_per_day: f64,
    days: u32,
    seed: u64,
) -> (Vec<Alert>, u64) {
    let mut rng = SplitMix64::new(seed);
    let mut raised: BTreeMap<(u32, u32, u64), Alert> = BTreeMap::new();
    let mut attempts = 0u64;
    for b in &fleet.buildings {
        let busy = 0.6 + 0.1 * (b.cars.min(10) as f64);
        for c in 0..b.cars {
            let rate = base_cycles_per_day * busy * (0.7 + 0.6 * rng.next_f64());
            let mut cycles = rng.below(SERVICE_EVERY_CYCLES);
            for _ in 0..days {
                cycles += rate as u64;
                let interval = cycles / SERVICE_EVERY_CYCLES;
                let left = SERVICE_EVERY_CYCLES - cycles % SERVICE_EVERY_CYCLES;
                let due = left as f64 / rate;
                if due <= ALERT_DAYS {
                    attempts += 1;
                    raised.entry((b.id, c, interval)).or_insert(Alert {
                        building: b.id,
                        car: c,
                        due_in_days: round_to(due, 1),
                    });
                }
            }
        }
    }
    (raised.into_values().collect(), attempts)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keying_by_car_flattens_hot_partitions() {
        let f = Fleet::generate(2000, 64, 3);
        let by_b = f.partition_spread(KeyBy::Building);
        let by_c = f.partition_spread(KeyBy::Car);
        assert!(by_c.skew < by_b.skew, "{by_c:?} vs {by_b:?}");
        assert!((by_b.mean - by_c.mean).abs() < 1e-6);
    }

    #[test]
    fn growing_the_ingest_tier_moves_few_keys_with_a_partition_table() {
        let f = Fleet::generate(2000, 64, 3);
        let m = moves_when_growing(&f, 4, 5);
        assert!(m.partition_table < 0.3, "{m:?}");
        assert!(m.mod_n > 0.7, "{m:?}");
        // Balanced: every node within one partition of the others, and
        // growing moves only what the new node takes.
        for nodes in 1..=9 {
            let t = partition_table(64, nodes);
            let counts: Vec<usize> = (0..nodes)
                .map(|n| t.iter().filter(|&&o| o == n).count())
                .collect();
            assert!(
                counts.iter().max().unwrap() - counts.iter().min().unwrap() <= 1,
                "{nodes}: {counts:?}"
            );
            if nodes > 1 {
                let prev = partition_table(64, nodes - 1);
                assert!(t.iter().zip(&prev).all(|(a, b)| a == b || *a == nodes - 1));
            }
        }
        assert_eq!(assign(5, 64, 1), 0);
    }

    #[test]
    fn the_careful_consumer_is_exact_and_the_naive_one_is_not() {
        let cycles = [3000, 2900, 3100, 2800];
        let careful = run_telemetry(&cycles, LinkConfig::default(), Consumer::Careful);
        assert_eq!(careful.cloud_door_cycles, careful.true_door_cycles);
        assert_eq!(careful.wrong_final_status, 0);
        let naive = run_telemetry(&cycles, LinkConfig::default(), Consumer::Naive);
        assert!(
            naive.cloud_door_cycles > naive.true_door_cycles,
            "duplicates are double counted"
        );
        assert!(naive.status_regressions > 0);
    }

    #[test]
    fn an_overflowing_edge_buffer_loses_events_but_not_totals() {
        let link = LinkConfig {
            edge_buffer: 100,
            ..LinkConfig::default()
        };
        let r = run_telemetry(&[3000, 3000], link, Consumer::Careful);
        assert!(r.dropped_at_edge > 0);
        assert_eq!(r.cloud_door_cycles, r.true_door_cycles);
    }

    #[test]
    fn alerts_are_raised_once_per_car_and_interval() {
        let f = Fleet::generate(500, 64, 3);
        let (alerts, attempts) = maintenance_alerts(&f, 3000.0, 30, 5);
        assert!(!alerts.is_empty());
        assert!(
            attempts > alerts.len() as u64,
            "the rule fires every day; the store keeps one"
        );
        assert!(alerts.iter().all(|a| a.due_in_days <= ALERT_DAYS));
    }
}
