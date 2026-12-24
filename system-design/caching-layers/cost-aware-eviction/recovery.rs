//! The failure test: what a large scan and the loss of the flash tier do to
//! each policy, and how long the damage lasts.
//!
//! Every measurement is a **difference between two runs**: the same user
//! reads with and without the incident. The hit ratio of a short window
//! jumps around by a point or two on its own; comparing with the undisturbed
//! run removes that noise, so "back to normal" has an exact meaning here:
//! the start of the first three windows of [`WINDOW`] user reads in a row that
//! are at most one point below the same windows of the undisturbed run.
//!
//! Author: Animesh Kumar Dubey

use crate::flash::FlashConfig;
use crate::policy::{Item, PolicyKind};
use crate::rng::{pct, round_to};
use crate::sim::{Sim, Source};
use crate::trace::{Workload, COLD_BASE};

/// User reads per measuring window.
pub const WINDOW: usize = 1_000;
/// User reads before the incident.
pub const WARMUP: usize = 100_000;
/// User reads after the incident starts.
pub const AFTER: usize = 60_000;
/// The seed of the user reads.
pub const SEED: u64 = 7;
/// Rows the scan reads.
pub const SCAN_ROWS: u64 = 10_000;

/// User reads for which the flash tier is down.
pub const FLASH_DOWN: usize = 10_000;

/// What goes wrong after the warm-up.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Incident {
    /// The scan runs alone, between two user reads: a job in a quiet hour.
    ScanAlone,
    /// Two scan rows before each user read: a job during the day.
    ScanMixed,
    /// The same, but the job reads every row twice in a row, for example
    /// once to check it and once to copy it.
    ScanTwice,
    /// The flash device dies; an empty one replaces it after [`FLASH_DOWN`]
    /// reads.
    FlashLoss,
}

impl Incident {
    /// The name used in reports.
    pub fn as_str(self) -> &'static str {
        match self {
            Incident::ScanAlone => "scan alone",
            Incident::ScanMixed => "scan mixed with user reads",
            Incident::ScanTwice => "scan reading each row twice",
            Incident::FlashLoss => "flash lost",
        }
    }
}

/// How one policy came through one incident.
#[derive(Debug, Clone, PartialEq)]
pub struct Recovery {
    /// The policy's name.
    pub policy: &'static str,
    /// Hit ratio of user reads over the last ten windows before it, percent.
    pub before_pct: f64,
    /// The largest gap to the undisturbed run in one window, in points.
    pub worst_drop_pts: f64,
    /// User reads until back to normal; `None` if not within [`AFTER`].
    pub reads_to_recover: Option<usize>,
    /// User reads that went to the database only because of it.
    pub extra_db_reads: i64,
    /// Hit ratio per window of the disturbed run, percent.
    pub windows_pct: Vec<f64>,
}

/// Hits per window of user reads, with or without the incident.
fn hits_per_window(mut sim: Sim, trace: &[Item], incident: Option<Incident>) -> Vec<u64> {
    let mut hits = vec![0; trace.len() / WINDOW];
    let mut row = 0;
    let mut scan = |sim: &mut Sim, rows: u64| {
        for _ in 0..rows.min(SCAN_ROWS - row) {
            row += 1;
            for _ in 0..1 + u32::from(incident == Some(Incident::ScanTwice)) {
                sim.read(Workload::Zipf.item(COLD_BASE + row));
            }
        }
    };
    for (i, &item) in trace.iter().enumerate() {
        match incident {
            Some(Incident::ScanAlone) if i == WARMUP => scan(&mut sim, SCAN_ROWS),
            Some(Incident::ScanMixed | Incident::ScanTwice) if i >= WARMUP => scan(&mut sim, 2),
            Some(Incident::FlashLoss) => {
                let flash = sim.cache_mut().flash_mut();
                match flash {
                    Some(f) if i == WARMUP => f.fail(),
                    Some(f) if i == WARMUP + FLASH_DOWN => f.recover(),
                    _ => {}
                }
            }
            _ => {}
        }
        hits[i / WINDOW] += u64::from(sim.read(item) != Source::Database);
    }
    hits
}

/// Run `incident` against `kind` with `capacity` bytes of memory.
pub fn measure(
    kind: PolicyKind,
    capacity: u64,
    flash: Option<FlashConfig>,
    incident: Incident,
) -> Recovery {
    let trace = Workload::Zipf.trace(WARMUP + AFTER, SEED);
    let sim = || {
        Sim::new(
            kind.build(capacity, (capacity / trace[0].size) as usize),
            flash,
        )
    };
    let calm = hits_per_window(sim(), &trace, None);
    let hurt = hits_per_window(sim(), &trace, Some(incident));
    let start = WARMUP / WINDOW;
    let share = |h: u64| pct(h, WINDOW as u64);
    let missing = |w: usize| calm[w] as i64 - hurt[w] as i64;
    let normal = |w: usize| missing(w) * 100 <= WINDOW as i64;
    let back = (start..hurt.len() - 2).find(|&w| (w..w + 3).all(normal));
    let worst = (start..hurt.len()).map(missing).max().unwrap_or(0);
    Recovery {
        policy: kind.as_str(),
        before_pct: round_to(
            hurt[start - 10..start]
                .iter()
                .map(|&h| share(h))
                .sum::<f64>()
                / 10.0,
            2,
        ),
        worst_drop_pts: round_to(100.0 * worst as f64 / WINDOW as f64, 2),
        reads_to_recover: back.map(|w| (w - start) * WINDOW),
        extra_db_reads: (start..hurt.len()).map(missing).sum(),
        windows_pct: hurt.iter().map(|&h| share(h)).collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_happens_before_the_incident() {
        let trace = Workload::Zipf.trace(WARMUP + 5_000, SEED);
        let sim = || Sim::new(PolicyKind::Lru.build(200_000, 200), None);
        let calm = hits_per_window(sim(), &trace, None);
        let hurt = hits_per_window(sim(), &trace, Some(Incident::ScanAlone));
        let start = WARMUP / WINDOW;
        assert_eq!(calm.len(), 105);
        assert_eq!(calm[..start], hurt[..start]);
        assert!(calm[start] > hurt[start], "the scan is visible at once");
        assert_eq!(calm[start + 2..], hurt[start + 2..], "and gone after it");
    }

    #[test]
    fn incident_names_differ() {
        let all = [
            Incident::ScanAlone,
            Incident::ScanMixed,
            Incident::ScanTwice,
            Incident::FlashLoss,
        ];
        let names: std::collections::HashSet<_> = all.iter().map(|i| i.as_str()).collect();
        assert_eq!(names.len(), all.len());
    }
}
