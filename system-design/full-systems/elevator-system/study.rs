//! The experiments behind the worked examples and the load test: the
//! same seeded passengers run through every dispatch configuration.
//!
//! * [`run_pattern`]: half an hour of one traffic pattern, then up to half
//!   an hour more for the last passengers to arrive.
//! * [`run_day`]: a whole working day (24 hours, about 17,500 trips) on
//!   the virtual clock; quiet stretches are skipped, so a day takes about
//!   a second.
//!
//! Results are computed once per process and cached, because the golden
//! files, the regression tests, the diagrams' numbers and the load test
//! all read them.
//!
//! Author: Animesh Kumar Dubey

use crate::dispatch::{Collective, DestinationDispatch, Dispatcher, Etd, NearestCar};
use crate::sim::{Sim, SimConfig, SimReport};
use crate::traffic::{day_profile, generate, pattern_trips, Pattern};
use std::sync::OnceLock;

/// Seed of every experiment.
pub const SEED: u64 = 42;
/// People per upper floor (floors 1 to 39): 3,120 in the tower.
pub const PEOPLE_PER_FLOOR: u32 = 80;
/// Length of one pattern run, s.
pub const PATTERN_S: f64 = 1800.0;

/// The building of every experiment.
pub fn building() -> SimConfig {
    SimConfig::default()
}

/// Population of the building.
pub fn population(cfg: &SimConfig) -> u32 {
    (cfg.floors as u32 - 1) * PEOPLE_PER_FLOOR
}

/// The dispatch configurations compared.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Config {
    /// Nearest car (figure of suitability).
    Nearest,
    /// Collective control (LOOK), shared calls.
    Collective,
    /// Estimated time to destination.
    Etd,
    /// Destination dispatch.
    Dd,
    /// ETD with low-rise and high-rise banks.
    EtdZoned,
}

impl Config {
    /// Every configuration, in report order.
    pub const ALL: [Config; 5] = [
        Config::Nearest,
        Config::Collective,
        Config::Etd,
        Config::Dd,
        Config::EtdZoned,
    ];

    /// Name used in reports.
    pub fn name(self) -> &'static str {
        match self {
            Config::Nearest => "nearest car",
            Config::Collective => "collective (LOOK)",
            Config::Etd => "ETD",
            Config::Dd => "destination dispatch",
            Config::EtdZoned => "ETD + zoning",
        }
    }

    /// The building settings and the dispatcher.
    pub fn build(self) -> (SimConfig, Box<dyn Dispatcher>) {
        let cfg = building();
        match self {
            Config::Nearest => (cfg, Box::new(NearestCar)),
            Config::Collective => (cfg, Box::new(Collective)),
            Config::Etd => (cfg, Box::new(Etd::default())),
            Config::Dd => (cfg, Box::new(DestinationDispatch::default())),
            Config::EtdZoned => (cfg.zoned(), Box::new(Etd::default())),
        }
    }
}

/// One configuration on one pattern.
#[derive(Debug, Clone, PartialEq)]
pub struct PatternRun {
    /// Configuration.
    pub config: Config,
    /// Pattern.
    pub pattern: Pattern,
    /// What it measured.
    pub report: SimReport,
}

/// Half an hour of `p` with configuration `c`, then up to half an hour
/// for the last passengers.
pub fn run_pattern(c: Config, p: Pattern, seed: u64) -> PatternRun {
    let (cfg, d) = c.build();
    let trips = pattern_trips(p, population(&cfg), cfg.floors, PATTERN_S, seed);
    let mut sim = Sim::new(cfg, d, trips);
    sim.run_all(2.0 * PATTERN_S);
    PatternRun {
        config: c,
        pattern: p,
        report: sim.report(),
    }
}

/// Every configuration on every pattern (cached).
pub fn comparison() -> &'static [PatternRun] {
    static RUNS: OnceLock<Vec<PatternRun>> = OnceLock::new();
    RUNS.get_or_init(|| {
        let mut out = Vec::new();
        for p in Pattern::ALL {
            for c in Config::ALL {
                out.push(run_pattern(c, p, SEED));
            }
        }
        out
    })
}

/// One configuration over a whole day.
#[derive(Debug, Clone, PartialEq)]
pub struct DayRun {
    /// Configuration.
    pub config: Config,
    /// The whole day.
    pub report: SimReport,
    /// Per hour: (hour, delivered, mean wait s, p95 wait s).
    pub by_hour: Vec<(u32, u64, f64, f64)>,
    /// Door cycles per car over the day.
    pub door_cycles_per_car: Vec<u64>,
}

/// A whole working day with configuration `c`.
pub fn run_day(c: Config) -> DayRun {
    let (cfg, d) = c.build();
    let trips = generate(&day_profile(), population(&cfg), cfg.floors, SEED);
    let mut sim = Sim::new(cfg, d, trips);
    sim.run_until(86_400.0);
    sim.run_all(86_400.0 + 3_600.0);
    let mut by_hour = Vec::new();
    for h in 0..24u32 {
        let (a, b) = (h as f64 * 3600.0, (h + 1) as f64 * 3600.0);
        let waits: Vec<f64> = sim
            .pax
            .iter()
            .filter(|p| p.done_s.is_some() && p.arrive_s >= a && p.arrive_s < b)
            .map(|p| p.wait_s)
            .collect();
        let n = waits.len();
        let mean = if n == 0 {
            0.0
        } else {
            waits.iter().sum::<f64>() / n as f64
        };
        by_hour.push((
            h,
            n as u64,
            crate::rng::round_to(mean, 1),
            crate::rng::round_to(crate::sim::percentile(&waits, 0.95), 1),
        ));
    }
    DayRun {
        config: c,
        report: sim.report(),
        by_hour,
        door_cycles_per_car: sim.cars.iter().map(|c| c.door_cycles).collect(),
    }
}

/// Every configuration over the same day (cached).
pub fn day_runs() -> &'static [DayRun] {
    static RUNS: OnceLock<Vec<DayRun>> = OnceLock::new();
    RUNS.get_or_init(|| Config::ALL.iter().map(|&c| run_day(c)).collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_pattern_run_is_deterministic_and_complete() {
        let a = run_pattern(Config::Etd, Pattern::Interfloor, 7);
        let b = run_pattern(Config::Etd, Pattern::Interfloor, 7);
        assert_eq!(a, b);
        assert_eq!(a.report.delivered, a.report.passengers);
        assert_eq!(a.report.violations, 0);
    }

    #[test]
    fn destination_dispatch_beats_collective_control_at_heavy_up_peak() {
        let c = run_pattern(Config::Collective, Pattern::HeavyUpPeak, SEED).report;
        let d = run_pattern(Config::Dd, Pattern::HeavyUpPeak, SEED).report;
        assert!(
            d.wait_avg_s * 2.0 < c.wait_avg_s,
            "{} vs {}",
            d.wait_avg_s,
            c.wait_avg_s
        );
        assert!(d.hc5_peak > c.hc5_peak);
        assert!(
            d.stops < c.stops,
            "fewer stops per trip is where the gain comes from"
        );
    }
}
