//! Failure detectors: deciding, from heartbeats alone, that a node is down.
//!
//! No node can *know* that another has crashed: a crashed node, a slow
//! one and a network that drops packets all look the same, silence. A
//! failure detector turns silence into a suspicion, and every choice of
//! when to suspect trades **detection time** (writes keep going to a dead
//! node until it is suspected, and are lost) against **false suspicions**
//! (a live node with one slow heartbeat gets its writes diverted to
//! hints, and a flapping detector moves load around for nothing).
//!
//! * [`TimeoutDetector`]: suspect after a fixed silence. Simple, but the
//!   right timeout depends on the network: too short and a GC pause looks
//!   like a crash, too long and a real crash is noticed late.
//! * [`PhiAccrual`] (Hayashibara et al., 2004; used by Cassandra and Akka):
//!   instead of yes or no, output a suspicion level
//!   `phi = -log10(P(a heartbeat this late | the node is alive))`, learned
//!   from the recent intervals between heartbeats. `phi = 8` means "the
//!   chance that a live node is this late is 10^-8". The threshold is a
//!   probability, not a duration, so the same setting adapts to a fast LAN
//!   or a slow WAN. Like Cassandra, this assumes exponentially distributed
//!   intervals, which gives `phi = elapsed / mean * log10(e)`: with
//!   heartbeats every 100 ms, `phi = 8` is reached after about 1.8 s of
//!   silence.
//!
//! Time is passed in (milliseconds), so the detectors are deterministic.
//!
//! Author: Animesh Kumar Dubey

use std::collections::VecDeque;

/// log10(e): converts "elapsed / mean" into phi for exponential intervals.
pub const LOG10_E: f64 = std::f64::consts::LOG10_E;

/// A failure detector fed with heartbeat arrival times.
pub trait Detector {
    /// A heartbeat arrived at `now_ms`.
    fn heartbeat(&mut self, now_ms: u64);
    /// Whether the node is suspected at `now_ms`.
    fn suspect(&self, now_ms: u64) -> bool;
    /// A short name for tables.
    fn name(&self) -> String;
}

/// Suspect after `timeout_ms` without a heartbeat.
#[derive(Debug, Clone)]
pub struct TimeoutDetector {
    timeout_ms: u64,
    last_ms: Option<u64>,
}

impl TimeoutDetector {
    /// A detector with this timeout.
    pub fn new(timeout_ms: u64) -> Self {
        TimeoutDetector {
            timeout_ms,
            last_ms: None,
        }
    }
}

impl Detector for TimeoutDetector {
    fn heartbeat(&mut self, now_ms: u64) {
        self.last_ms = Some(now_ms);
    }

    fn suspect(&self, now_ms: u64) -> bool {
        self.last_ms
            .is_some_and(|l| now_ms.saturating_sub(l) > self.timeout_ms)
    }

    fn name(&self) -> String {
        format!("timeout {} ms", self.timeout_ms)
    }
}

/// The phi-accrual failure detector.
#[derive(Debug, Clone)]
pub struct PhiAccrual {
    threshold: f64,
    window: usize,
    intervals: VecDeque<u64>,
    sum: u64,
    last_ms: Option<u64>,
    first_interval_ms: u64,
}

impl PhiAccrual {
    /// A detector that suspects when phi exceeds `threshold`, learning the
    /// mean interval from the last `window` heartbeats. Until two
    /// heartbeats have arrived it assumes `first_interval_ms`.
    pub fn new(threshold: f64, window: usize, first_interval_ms: u64) -> Self {
        PhiAccrual {
            threshold,
            window: window.max(1),
            intervals: VecDeque::new(),
            sum: 0,
            last_ms: None,
            first_interval_ms: first_interval_ms.max(1),
        }
    }

    /// Cassandra's defaults: threshold 8, a window of 1,000 intervals.
    pub fn cassandra(heartbeat_ms: u64) -> Self {
        PhiAccrual::new(8.0, 1_000, heartbeat_ms)
    }

    /// The mean interval between heartbeats seen so far, ms.
    pub fn mean_ms(&self) -> f64 {
        if self.intervals.is_empty() {
            self.first_interval_ms as f64
        } else {
            self.sum as f64 / self.intervals.len() as f64
        }
    }

    /// The suspicion level at `now_ms` (0 before the first heartbeat).
    pub fn phi(&self, now_ms: u64) -> f64 {
        match self.last_ms {
            None => 0.0,
            Some(l) => now_ms.saturating_sub(l) as f64 / self.mean_ms() * LOG10_E,
        }
    }

    /// How long a silence it takes to reach the threshold now, ms.
    pub fn silence_to_suspect_ms(&self) -> f64 {
        self.threshold * self.mean_ms() / LOG10_E
    }
}

impl Detector for PhiAccrual {
    fn heartbeat(&mut self, now_ms: u64) {
        if let Some(l) = self.last_ms {
            let gap = now_ms.saturating_sub(l);
            self.intervals.push_back(gap);
            self.sum += gap;
            if self.intervals.len() > self.window {
                self.sum -= self.intervals.pop_front().expect("not empty");
            }
        }
        self.last_ms = Some(now_ms);
    }

    fn suspect(&self, now_ms: u64) -> bool {
        self.phi(now_ms) > self.threshold
    }

    fn name(&self) -> String {
        format!("phi > {}", self.threshold)
    }
}

/// What one detector did on a heartbeat trace.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DetectorRun {
    /// The detector's name.
    pub name: String,
    /// Times a live node was suspected (each suspicion counted once).
    pub false_suspicions: u64,
    /// Milliseconds a live node spent wrongly suspected.
    pub false_suspicion_ms: u64,
    /// Milliseconds from the crash to the first suspicion (`None`: never).
    pub detection_ms: Option<u64>,
}

/// Feed a heartbeat trace to a detector and check it every millisecond
/// from 0 to `end_ms`. The node is alive until `crash_ms`.
pub fn evaluate(d: &mut dyn Detector, beats: &[u64], crash_ms: u64, end_ms: u64) -> DetectorRun {
    let mut next = 0;
    let mut suspected = false;
    let mut run = DetectorRun {
        name: d.name(),
        false_suspicions: 0,
        false_suspicion_ms: 0,
        detection_ms: None,
    };
    for t in 0..=end_ms {
        while next < beats.len() && beats[next] <= t {
            d.heartbeat(beats[next]);
            next += 1;
        }
        let s = d.suspect(t);
        if t < crash_ms {
            if s {
                run.false_suspicion_ms += 1;
                if !suspected {
                    run.false_suspicions += 1;
                }
            }
        } else if s && run.detection_ms.is_none() {
            run.detection_ms = Some(t - crash_ms);
        }
        suspected = s;
    }
    run
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn timeout_detector_suspects_after_the_silence() {
        let mut d = TimeoutDetector::new(300);
        assert!(!d.suspect(10_000), "never heard from: not suspected yet");
        d.heartbeat(1_000);
        assert!(!d.suspect(1_300));
        assert!(d.suspect(1_301));
        d.heartbeat(1_400);
        assert!(!d.suspect(1_500));
    }

    #[test]
    fn phi_grows_with_silence_and_adapts_to_the_interval() {
        let mut fast = PhiAccrual::cassandra(100);
        let mut slow = PhiAccrual::cassandra(1_000);
        for i in 0..=20 {
            fast.heartbeat(i * 100);
            slow.heartbeat(i * 1_000);
        }
        assert_eq!(fast.mean_ms(), 100.0);
        // phi = elapsed / mean * log10(e): 1 s of silence is 4.3 for the
        // fast node and 0.43 for the slow one.
        assert!((fast.phi(3_000) - 4.343).abs() < 0.001);
        assert!((slow.phi(21_000) - 0.434).abs() < 0.001);
        assert!(!fast.suspect(2_000 + 1_842));
        assert!(fast.suspect(2_000 + 1_843));
        assert!((fast.silence_to_suspect_ms() - 1_842.07).abs() < 0.01);
        assert!(
            !slow.suspect(20_000 + 15_000),
            "same silence, slower node: fine"
        );
    }

    #[test]
    fn a_pause_fools_a_short_timeout_but_not_phi() {
        // Heartbeats every 100 ms, a 600 ms pause at 2 s, a crash at 5 s.
        let mut beats: Vec<u64> = (0..50)
            .map(|i| i * 100)
            .filter(|t| !(2_100..2_700).contains(t))
            .collect();
        beats.sort_unstable();
        let short = evaluate(&mut TimeoutDetector::new(300), &beats, 5_000, 8_000);
        let phi = evaluate(&mut PhiAccrual::cassandra(100), &beats, 5_000, 8_000);
        assert_eq!(short.false_suspicions, 1);
        assert_eq!(phi.false_suspicions, 0);
        assert!(short.detection_ms.unwrap() < phi.detection_ms.unwrap());
    }
}
