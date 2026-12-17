//! How big should a bulkhead be? Fixed sizes from Little's law and the
//! Erlang B formula, and adaptive limits that learn the size from latency.
//!
//! * [`littles_law`]: in a stable system the average number of calls in
//!   flight is `L = lambda * W` (arrival rate times time in the system). A
//!   bulkhead smaller than that rejects calls even when nothing is wrong.
//! * [`erlang_b`] and [`size_for_blocking`]: `L` is only the *average*.
//!   Calls arrive at random, so a pool of exactly `L` slots is full a large
//!   part of the time. For a pool with no queue (reject when full) and
//!   Poisson arrivals, the Erlang B formula gives the exact fraction
//!   rejected for `c` slots and an offered load of `A = lambda * W`
//!   erlangs, whatever the shape of the latency distribution.
//! * [`Limit`]: a concurrency limit that can change while running.
//!   [`FixedLimit`] never moves; [`AimdLimit`] adds one when a call
//!   succeeds with the pool busy and multiplies by 0.9 on a timeout or
//!   rejection by the dependency (TCP Reno's rule, as in Netflix's
//!   concurrency-limits `AIMDLimit`); [`GradientLimit`] compares a fast
//!   and a slow average of the round-trip time and shrinks the limit as
//!   the fast one rises above the slow one (the idea of Netflix's
//!   `Gradient2Limit`): queueing at the dependency shows up as latency
//!   before it shows up as errors.
//!
//! Everything here is pure arithmetic on numbers passed in (no clock), so
//! the simulation and the HTTP gateway drive the same code.
//!
//! Author: Animesh Kumar Dubey

/// Average concurrency from Little's law: `rate_per_s * latency_ms / 1000`.
pub fn littles_law(rate_per_s: f64, latency_ms: f64) -> f64 {
    rate_per_s * latency_ms / 1000.0
}

/// The fraction of calls rejected by a pool of `slots` with no queue, for an
/// offered load of `erlangs` (= rate x mean latency), Poisson arrivals.
///
/// Computed with the stable recursion `B(0) = 1`,
/// `B(c) = A * B(c-1) / (c + A * B(c-1))`.
pub fn erlang_b(erlangs: f64, slots: usize) -> f64 {
    let mut b = 1.0;
    for c in 1..=slots {
        b = erlangs * b / (c as f64 + erlangs * b);
    }
    b
}

/// The smallest pool (no queue) that rejects at most `max_blocking` of the
/// calls at `erlangs` of offered load.
pub fn size_for_blocking(erlangs: f64, max_blocking: f64) -> usize {
    let mut b = 1.0;
    let mut c = 0;
    while b > max_blocking {
        c += 1;
        b = erlangs * b / (c as f64 + erlangs * b);
    }
    c
}

/// A concurrency limit that may change as calls complete.
pub trait Limit: Send {
    /// The current limit (at least 1).
    fn limit(&self) -> usize;
    /// One finished call: its round-trip time in microseconds, how many
    /// calls were in flight when it started (including itself), and whether
    /// it was dropped (timed out or refused by the dependency).
    fn on_sample(&mut self, rtt_us: u64, in_flight: usize, dropped: bool);
    /// A short name for reports (`fixed`, `aimd`, `gradient`).
    fn name(&self) -> &'static str;
}

/// A limit that never changes: the classic bulkhead.
#[derive(Debug, Clone)]
pub struct FixedLimit(pub usize);

impl Limit for FixedLimit {
    fn limit(&self) -> usize {
        self.0.max(1)
    }
    fn on_sample(&mut self, _rtt_us: u64, _in_flight: usize, _dropped: bool) {}
    fn name(&self) -> &'static str {
        "fixed"
    }
}

/// Additive increase, multiplicative decrease.
///
/// * a dropped call (timeout, or a sample slower than `timeout_us`):
///   `limit = max(min, limit * backoff)`;
/// * a good call while the pool was at least half used: `limit + 1`;
/// * a good call with the pool mostly idle: unchanged (do not grow a limit
///   the traffic is not testing).
#[derive(Debug, Clone)]
pub struct AimdLimit {
    limit: f64,
    /// Smallest limit.
    pub min: usize,
    /// Largest limit.
    pub max: usize,
    /// Multiplier on a drop (0.9 in Netflix's library).
    pub backoff: f64,
    /// A sample slower than this counts as a drop.
    pub timeout_us: u64,
}

impl AimdLimit {
    /// Start at `initial`, between `min` and `max`.
    pub fn new(initial: usize, min: usize, max: usize, timeout_us: u64) -> Self {
        AimdLimit {
            limit: initial.clamp(min.max(1), max) as f64,
            min: min.max(1),
            max,
            backoff: 0.9,
            timeout_us,
        }
    }
}

impl Limit for AimdLimit {
    fn limit(&self) -> usize {
        self.limit as usize
    }
    fn on_sample(&mut self, rtt_us: u64, in_flight: usize, dropped: bool) {
        if dropped || rtt_us > self.timeout_us {
            self.limit = (self.limit * self.backoff).max(self.min as f64);
        } else if in_flight * 2 >= self.limit as usize {
            self.limit = (self.limit + 1.0).min(self.max as f64);
        }
    }
    fn name(&self) -> &'static str {
        "aimd"
    }
}

/// A gradient limit after Netflix's `Gradient2Limit`.
///
/// It keeps two exponential averages of the round-trip time: a *short* one
/// that follows the last few calls and a *long* one over hundreds of calls
/// (the "no load" latency). Then, for each sample while the pool is at
/// least half used:
///
/// ```text
/// gradient  = clamp(tolerance * long / short, 0.5, 1.0)
/// new_limit = limit * gradient + queue_size
/// limit     = limit * (1 - smoothing) + new_limit * smoothing
/// ```
///
/// While latency is normal the gradient is 1 and the limit creeps up by
/// `queue_size * smoothing` per sample; when calls start to queue at the
/// dependency the short average rises above `tolerance * long` and the
/// limit shrinks, at most halving per step. When the short average falls
/// far below the long one (load just went away) the long average is pulled
/// down quickly so it does not remember the bad period for too long.
///
/// Two deliberate differences from the library. First, a dropped call (a timeout)
/// multiplies the limit by `backoff` (0.9, as in AIMD) and does not enter
/// the long average. Fed into the long average, a stream of timeouts makes
/// "every call takes the whole timeout" the new normal, the gradient
/// returns to 1 and the limit grows back while every call fails (the
/// simulation showed exactly that before this rule was added; see the
/// regression test `regression_gradient_learns_timeouts_as_normal`).
/// Second, while the short average is above `tolerance * long` the long
/// average learns ten times more slowly, so ten seconds of overload are
/// not taken for the new normal after a few hundred calls (the library's
/// limit drifts back up under a sustained overload; see
/// `regression_gradient_drifts_up_under_sustained_overload`).
#[derive(Debug, Clone)]
pub struct GradientLimit {
    limit: f64,
    /// Smallest limit.
    pub min: usize,
    /// Largest limit.
    pub max: usize,
    /// How much slower than the long average a call may be before the limit
    /// shrinks (1.5 in Netflix's library: 50% slower is tolerated).
    pub tolerance: f64,
    /// Weight of a new limit (0.2).
    pub smoothing: f64,
    /// Headroom added each step, so the limit can probe upwards.
    pub queue_size: f64,
    /// A dropped call counts as this round-trip time in the short average.
    pub timeout_us: u64,
    /// Multiplier on a dropped call (0.9).
    pub backoff: f64,
    /// How much more slowly the long average learns while calls queue (10).
    pub congested_slowdown: f64,
    short: Ema,
    long: Ema,
}

/// An exponential moving average with a warm-up (a plain mean for the first
/// `window` samples, like Netflix's `ExpAvgMeasurement`).
#[derive(Debug, Clone)]
struct Ema {
    window: usize,
    count: usize,
    value: f64,
}

impl Ema {
    fn new(window: usize) -> Self {
        Ema {
            window: window.max(1),
            count: 0,
            value: 0.0,
        }
    }
    fn add(&mut self, x: f64) -> f64 {
        self.add_slowed(x, 1.0)
    }
    /// Add a sample with `1/slow` of its usual weight.
    fn add_slowed(&mut self, x: f64, slow: f64) -> f64 {
        let f = if self.count < self.window {
            self.count += 1;
            1.0 / self.count as f64
        } else {
            2.0 / (self.window as f64 + 1.0)
        };
        self.value += (x - self.value) * f / slow;
        self.value
    }
}

impl GradientLimit {
    /// Start at `initial`, between `min` and `max`, with the library's
    /// defaults (tolerance 1.5, smoothing 0.2, queue size 4, a short window
    /// of 10 samples and a long one of 600).
    pub fn new(initial: usize, min: usize, max: usize, timeout_us: u64) -> Self {
        GradientLimit {
            limit: initial.clamp(min.max(1), max) as f64,
            min: min.max(1),
            max,
            tolerance: 1.5,
            smoothing: 0.2,
            queue_size: 4.0,
            timeout_us,
            backoff: 0.9,
            congested_slowdown: 10.0,
            short: Ema::new(10),
            long: Ema::new(600),
        }
    }

    /// The current (short, long) RTT averages in microseconds.
    pub fn averages(&self) -> (f64, f64) {
        (self.short.value, self.long.value)
    }
}

impl Limit for GradientLimit {
    fn limit(&self) -> usize {
        self.limit as usize
    }
    fn on_sample(&mut self, rtt_us: u64, in_flight: usize, dropped: bool) {
        if dropped {
            // A timeout is not a latency to learn from: it would teach the
            // long average that timeouts are normal, and after a few hundred
            // of them the gradient would be 1 again and the limit would grow
            // while every call fails. Back off multiplicatively instead (as
            // AIMD does) and leave the long average alone.
            self.short.add(self.timeout_us.max(rtt_us) as f64);
            self.limit = (self.limit * self.backoff).max(self.min as f64);
            return;
        }
        let rtt = rtt_us.max(1) as f64;
        let short = self.short.add(rtt);
        // While calls are queueing (the short average is above the
        // tolerance), the long average learns `congested_slowdown` times
        // more slowly, so a sustained overload is not mistaken for the new
        // normal within a few hundred calls. A dependency that really became
        // slower is still learned, just later.
        let congested = self.long.count > 0 && short > self.tolerance * self.long.value;
        let long = if congested {
            self.long.add_slowed(rtt, self.congested_slowdown)
        } else {
            self.long.add(rtt)
        };
        if long / short > 2.0 {
            self.long.value *= 0.95;
        }
        // Application limited: the pool is mostly idle, so latency says
        // nothing about a bigger limit.
        if (in_flight as f64) < self.limit / 2.0 {
            return;
        }
        let gradient = (self.tolerance * long / short).clamp(0.5, 1.0);
        let new_limit = self.limit * gradient + self.queue_size;
        let smoothed = self.limit * (1.0 - self.smoothing) + new_limit * self.smoothing;
        self.limit = smoothed.clamp(self.min as f64, self.max as f64);
    }
    fn name(&self) -> &'static str {
        "gradient"
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn littles_law_is_rate_times_latency() {
        assert_eq!(littles_law(500.0, 20.0), 10.0);
        assert_eq!(littles_law(0.0, 1000.0), 0.0);
    }

    #[test]
    fn erlang_b_known_values() {
        // Textbook values: A = 1 erlang, 1 slot -> 1/2; A = 2, 2 slots -> 2/5.
        assert!((erlang_b(1.0, 1) - 0.5).abs() < 1e-12);
        assert!((erlang_b(2.0, 2) - 0.4).abs() < 1e-12);
        assert_eq!(erlang_b(5.0, 0), 1.0);
        // More slots never block more.
        for c in 1..40 {
            assert!(erlang_b(10.0, c + 1) < erlang_b(10.0, c));
        }
    }

    #[test]
    fn sizing_needs_more_than_the_average() {
        // 10 erlangs on average, but 0.1% blocking needs 21 slots.
        assert_eq!(size_for_blocking(10.0, 0.001), 21);
        assert!(erlang_b(10.0, 21) <= 0.001 && erlang_b(10.0, 20) > 0.001);
        assert_eq!(size_for_blocking(0.0, 0.001), 1);
        // Pooling: 4 pools of 10 erlangs need more slots than one of 40.
        assert!(4 * size_for_blocking(10.0, 0.001) > size_for_blocking(40.0, 0.001));
    }

    #[test]
    fn fixed_limit_never_moves() {
        let mut f = FixedLimit(8);
        f.on_sample(1_000_000, 8, true);
        assert_eq!((f.limit(), f.name()), (8, "fixed"));
        assert_eq!(FixedLimit(0).limit(), 1);
    }

    #[test]
    fn aimd_adds_one_and_backs_off() {
        let mut a = AimdLimit::new(10, 2, 50, 100_000);
        a.on_sample(5_000, 3, false); // pool mostly idle: unchanged
        assert_eq!(a.limit(), 10);
        a.on_sample(5_000, 9, false);
        assert_eq!(a.limit(), 11);
        a.on_sample(5_000, 9, true);
        assert_eq!(a.limit(), 9); // 11 * 0.9 = 9.9
        a.on_sample(200_000, 9, false); // too slow counts as a drop
        assert_eq!(a.limit(), 8);
        for _ in 0..100 {
            a.on_sample(0, 9, true);
        }
        assert_eq!(a.limit(), 2);
        for _ in 0..100 {
            a.on_sample(0, 60, false);
        }
        assert_eq!(a.limit(), 50);
    }

    #[test]
    fn gradient_grows_while_latency_is_flat_and_shrinks_when_it_rises() {
        let mut g = GradientLimit::new(10, 1, 200, 1_000_000);
        for _ in 0..200 {
            let l = g.limit();
            g.on_sample(20_000, l, false);
        }
        let grown = g.limit();
        assert!(grown > 100, "flat latency: limit grows ({grown})");
        for _ in 0..30 {
            let l = g.limit();
            g.on_sample(200_000, l, false);
        }
        assert!(
            g.limit() < grown / 3,
            "latency x10: limit shrinks ({})",
            g.limit()
        );
        let (short, long) = g.averages();
        assert!(short > long);
    }

    #[test]
    fn gradient_does_not_grow_when_the_pool_is_idle() {
        let mut g = GradientLimit::new(10, 1, 200, 1_000_000);
        for _ in 0..100 {
            g.on_sample(20_000, 2, false);
        }
        assert_eq!(g.limit(), 10);
    }

    #[test]
    fn gradient_treats_a_drop_as_a_timeout() {
        let mut g = GradientLimit::new(40, 1, 200, 1_000_000);
        for _ in 0..50 {
            g.on_sample(10_000, 40, false);
        }
        let before = g.limit();
        for _ in 0..10 {
            g.on_sample(0, 1, true);
        }
        assert!(g.limit() < before, "{} -> {}", before, g.limit());
    }
}
