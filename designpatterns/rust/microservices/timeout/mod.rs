//! # Timeout and deadline propagation
//!
//! A caller that waits forever for a slow dependency becomes slow itself.
//! Two tools fix that:
//!
//! * [`TimeLimiter`]: one call gets at most `timeout_ms`. If the downstream
//!   answers late anyway, the late answer is discarded. That check comes after
//!   the call and cannot stop it: a downstream that ignores its timeout still
//!   keeps the caller waiting.
//! * [`Deadline`]: a whole request has a budget (say 1000 ms). Every
//!   downstream call gets only what is **left** of it, optionally less
//!   through a per-call timeout, and once the budget is spent no further
//!   call is made at all ([`TimeoutError::DeadlineExceeded`]).
//!
//! ```text
//! budget 1000:  pricing 600 ok  -> 400 left
//!               inventory gets 400, needs 700 -> timeout at 1000 -> 0 left
//!               reviews: skipped (DeadlineExceeded), never called
//! ```
//!
//! [`SimulatedDownstream`] stands in for a network call: it takes a known
//! time on a [`ManualClock`], so everything is deterministic. Behaviour
//! matches `designpatterns/fixtures/regression/timeout.json`.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

pub use crate::microservices::circuitbreaker::{Clock, ManualClock};

/// Why a timed call failed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TimeoutError {
    /// The call did not finish within the timeout it was given.
    CallTimeout {
        /// The timeout the call had.
        timeout_ms: u64,
    },
    /// No budget was left; the call was not made.
    DeadlineExceeded,
    /// A timeout of 0 ms.
    InvalidTimeout,
    /// The downstream failed for another reason.
    Failed(String),
}

impl fmt::Display for TimeoutError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            TimeoutError::CallTimeout { timeout_ms } => {
                write!(f, "call did not finish within {timeout_ms} ms")
            }
            TimeoutError::DeadlineExceeded => write!(f, "request deadline exceeded"),
            TimeoutError::InvalidTimeout => write!(f, "timeout must be >= 1 ms"),
            TimeoutError::Failed(reason) => write!(f, "downstream failed: {reason}"),
        }
    }
}

impl std::error::Error for TimeoutError {}

/// An in-process stand-in for a network call that takes `duration_ms`.
///
/// Called with a timeout it either answers `value` after `duration_ms`, or,
/// if that is longer than the timeout, moves the clock by the timeout only
/// (the caller stopped waiting) and fails with [`TimeoutError::CallTimeout`].
#[derive(Debug, Clone)]
pub struct SimulatedDownstream<T: Clone> {
    clock: ManualClock,
    duration_ms: u64,
    value: T,
}

impl<T: Clone> SimulatedDownstream<T> {
    /// A downstream that takes `duration_ms` on `clock` and answers `value`.
    pub fn new(clock: ManualClock, duration_ms: u64, value: T) -> Self {
        SimulatedDownstream {
            clock,
            duration_ms,
            value,
        }
    }

    /// Makes the call with `timeout_ms`.
    ///
    /// # Errors
    /// [`TimeoutError::CallTimeout`] when `duration_ms > timeout_ms`.
    pub fn call(&self, timeout_ms: u64) -> Result<T, TimeoutError> {
        if self.duration_ms > timeout_ms {
            self.clock.advance(timeout_ms);
            return Err(TimeoutError::CallTimeout { timeout_ms });
        }
        self.clock.advance(self.duration_ms);
        Ok(self.value.clone())
    }
}

/// Runs one downstream call with a timeout and enforces it afterwards.
#[derive(Debug, Clone)]
pub struct TimeLimiter<C: Clock> {
    clock: C,
}

impl<C: Clock> TimeLimiter<C> {
    /// A limiter that measures calls with `clock`.
    pub fn new(clock: C) -> Self {
        TimeLimiter { clock }
    }

    /// Runs `downstream(timeout_ms)`. Finishing exactly at the timeout is in
    /// time; a downstream that returns after it broke its promise, so its
    /// answer is discarded.
    ///
    /// # Errors
    /// [`TimeoutError::InvalidTimeout`] for 0 ms,
    /// [`TimeoutError::CallTimeout`] when the call was late, or the
    /// downstream's own error.
    pub fn call<T>(
        &self,
        timeout_ms: u64,
        downstream: impl FnOnce(u64) -> Result<T, TimeoutError>,
    ) -> Result<T, TimeoutError> {
        if timeout_ms == 0 {
            return Err(TimeoutError::InvalidTimeout);
        }
        let started = self.clock.now_ms();
        let result = downstream(timeout_ms);
        if self.clock.now_ms().saturating_sub(started) > timeout_ms {
            return Err(TimeoutError::CallTimeout { timeout_ms });
        }
        result
    }
}

/// A request budget that starts when it is created.
///
/// ```
/// use designpatterns::microservices::timeout::*;
/// let clock = ManualClock::new(0);
/// let deadline = Deadline::new(clock.clone(), 1000);
/// let pricing = SimulatedDownstream::new(clock.clone(), 600, "price");
/// assert_eq!(deadline.call(|t| pricing.call(t), None), Ok("price"));
/// assert_eq!(deadline.remaining_ms(), 400);
/// let slow = SimulatedDownstream::new(clock.clone(), 700, "stock");
/// assert_eq!(deadline.call(|t| slow.call(t), None), Err(TimeoutError::CallTimeout { timeout_ms: 400 }));
/// assert_eq!(deadline.call(|t| slow.call(t), None), Err(TimeoutError::DeadlineExceeded));
/// ```
#[derive(Debug, Clone)]
pub struct Deadline<C: Clock> {
    clock: C,
    expires_at_ms: u64,
}

// `Clone` lets the deadline hand its clock to a `TimeLimiter`; both clocks in
// this crate are cheap to clone (a `ManualClock` clone shares the same time).
impl<C: Clock + Clone> Deadline<C> {
    /// Starts a budget of `budget_ms` now.
    pub fn new(clock: C, budget_ms: u64) -> Self {
        let expires_at_ms = clock.now_ms().saturating_add(budget_ms);
        Deadline {
            clock,
            expires_at_ms,
        }
    }

    /// The budget left, never below 0.
    pub fn remaining_ms(&self) -> u64 {
        self.expires_at_ms.saturating_sub(self.clock.now_ms())
    }

    /// True when nothing is left.
    pub fn is_expired(&self) -> bool {
        self.remaining_ms() == 0
    }

    /// Calls `downstream` with `min(remaining, timeout_ms)` (just the
    /// remaining budget when `timeout_ms` is `None`) through a
    /// [`TimeLimiter`]. A timed-out call does not end the request by itself;
    /// the request stops once the budget is spent.
    ///
    /// # Errors
    /// [`TimeoutError::DeadlineExceeded`] without calling when no budget is
    /// left; [`TimeoutError::InvalidTimeout`] for `Some(0)`; otherwise the
    /// errors of [`TimeLimiter::call`].
    pub fn call<T>(
        &self,
        downstream: impl FnOnce(u64) -> Result<T, TimeoutError>,
        timeout_ms: Option<u64>,
    ) -> Result<T, TimeoutError> {
        if timeout_ms == Some(0) {
            return Err(TimeoutError::InvalidTimeout);
        }
        let remaining = self.remaining_ms();
        if remaining == 0 {
            return Err(TimeoutError::DeadlineExceeded);
        }
        let limit = timeout_ms.map_or(remaining, |t| t.min(remaining));
        TimeLimiter::new(self.clock.clone()).call(limit, downstream)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn simulated_downstream_takes_its_duration_or_the_timeout() {
        let clock = ManualClock::new(0);
        let d = SimulatedDownstream::new(clock.clone(), 200, 1);
        assert_eq!(d.call(200), Ok(1)); // exactly at the timeout is in time
        assert_eq!(clock.now_ms(), 200);
        assert_eq!(
            d.call(150),
            Err(TimeoutError::CallTimeout { timeout_ms: 150 })
        );
        assert_eq!(clock.now_ms(), 350);
    }

    #[test]
    fn time_limiter_discards_a_late_answer() {
        let clock = ManualClock::new(0);
        let limiter = TimeLimiter::new(clock.clone());
        // A downstream that ignores its timeout and answers after 500 ms.
        let result = limiter.call(100, |_| {
            clock.advance(500);
            Ok("late")
        });
        assert_eq!(result, Err(TimeoutError::CallTimeout { timeout_ms: 100 }));
        assert_eq!(
            limiter.call(0, |_| Ok(())),
            Err(TimeoutError::InvalidTimeout)
        );
        assert_eq!(
            limiter.call(10, |_| Err::<(), _>(TimeoutError::Failed("boom".into()))),
            Err(TimeoutError::Failed("boom".into()))
        );
    }

    #[test]
    fn deadline_passes_down_the_remaining_budget() {
        let clock = ManualClock::new(0);
        let deadline = Deadline::new(clock.clone(), 1000);
        let mut given = Vec::new();
        for duration in [600, 700, 50] {
            let d = SimulatedDownstream::new(clock.clone(), duration, ());
            let _ = deadline.call(
                |t| {
                    given.push(t);
                    d.call(t)
                },
                None,
            );
        }
        assert_eq!(given, vec![1000, 400]); // the third call was never made
        assert!(deadline.is_expired());
    }

    #[test]
    fn per_call_timeout_caps_but_never_exceeds_the_budget() {
        let clock = ManualClock::new(0);
        let deadline = Deadline::new(clock.clone(), 300);
        let d = SimulatedDownstream::new(clock.clone(), 250, ());
        assert_eq!(deadline.call(|t| d.call(t), Some(1000)), Ok(()));
        assert_eq!(
            deadline.call(|t| d.call(t), Some(1000)),
            Err(TimeoutError::CallTimeout { timeout_ms: 50 })
        );
        let fresh = Deadline::new(clock.clone(), 1000);
        assert_eq!(
            fresh.call(|t| d.call(t), Some(100)),
            Err(TimeoutError::CallTimeout { timeout_ms: 100 })
        );
        assert_eq!(fresh.remaining_ms(), 900);
        assert_eq!(
            fresh.call(|t| d.call(t), Some(0)),
            Err(TimeoutError::InvalidTimeout)
        );
    }

    #[test]
    fn zero_budget_is_expired_at_once() {
        let clock = ManualClock::new(5);
        let deadline = Deadline::new(clock, 0);
        assert!(deadline.is_expired());
        assert_eq!(
            deadline.call(|_| Ok(()), None),
            Err(TimeoutError::DeadlineExceeded)
        );
    }
}
