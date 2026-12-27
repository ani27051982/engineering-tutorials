//! # Circuit Breaker
//!
//! Stops calling a dependency that keeps failing, so callers fail fast
//! instead of piling up on timeouts, and the dependency gets room to recover.
//!
//! ```text
//!            failures >= threshold
//!   CLOSED ----------------------------> OPEN
//!     ^                                   |  reset_timeout elapsed
//!     |  trial call succeeds              v
//!     +-------------------------------- HALF_OPEN
//!                trial call fails: back to OPEN (timer restarts)
//! ```
//!
//! * **CLOSED**: calls go through. Consecutive failures are counted; any
//!   success resets the count to zero.
//! * **OPEN**: calls are rejected without touching the dependency, until
//!   `reset_timeout_ms` has passed since the breaker opened.
//! * **HALF_OPEN**: one trial call is running and others are rejected. Success
//!   closes the breaker, failure re-opens it and restarts the timer.
//!
//! A call that started before the last state change no longer counts when it
//! finishes: a slow old success must not close an open breaker.
//!
//! Time comes from an injected [`Clock`], so tests move time by hand with a
//! [`ManualClock`] instead of sleeping. Behaviour matches
//! `designpatterns/fixtures/regression/circuitbreaker.json`.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;
use std::fmt;
use std::rc::Rc;
use std::time::Instant;

/// A source of "now" in milliseconds. Only differences between readings matter.
pub trait Clock {
    /// Current time in milliseconds since an arbitrary fixed point.
    fn now_ms(&self) -> u64;
}

/// Real time, measured from when the clock was created.
#[derive(Debug, Clone, Copy)]
pub struct SystemClock {
    start: Instant,
}

impl Default for SystemClock {
    fn default() -> Self {
        Self::new()
    }
}

impl SystemClock {
    /// A clock that starts at 0 now.
    pub fn new() -> Self {
        SystemClock {
            start: Instant::now(),
        }
    }
}

impl Clock for SystemClock {
    fn now_ms(&self) -> u64 {
        // Monotonic (`Instant`), unlike wall-clock time, so it never jumps back.
        u64::try_from(self.start.elapsed().as_millis()).unwrap_or(u64::MAX)
    }
}

/// A clock moved by hand. Clones share the same time, so a test can keep one
/// handle and give another to the breaker.
#[derive(Debug, Clone, Default)]
pub struct ManualClock {
    now: Rc<Cell<u64>>,
}

impl ManualClock {
    /// A clock at time `start_ms`.
    pub fn new(start_ms: u64) -> Self {
        ManualClock {
            now: Rc::new(Cell::new(start_ms)),
        }
    }

    /// Jumps to an absolute time.
    pub fn set(&self, ms: u64) {
        self.now.set(ms);
    }

    /// Moves time forward.
    pub fn advance(&self, ms: u64) {
        self.now.set(self.now.get() + ms);
    }
}

impl Clock for ManualClock {
    fn now_ms(&self) -> u64 {
        self.now.get()
    }
}

/// The three breaker states.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CircuitState {
    /// Normal operation.
    Closed,
    /// Failing fast.
    Open,
    /// Letting a trial call through.
    HalfOpen,
}

impl CircuitState {
    /// Upper-case name used in the fixtures, e.g. `"HALF_OPEN"`.
    pub fn as_str(self) -> &'static str {
        match self {
            CircuitState::Closed => "CLOSED",
            CircuitState::Open => "OPEN",
            CircuitState::HalfOpen => "HALF_OPEN",
        }
    }
}

impl fmt::Display for CircuitState {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Error from [`CircuitBreaker::call`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CircuitError<E> {
    /// The breaker is open; the operation was not run at all.
    Open,
    /// The operation ran and failed with this error.
    Inner(E),
}

impl<E: fmt::Display> fmt::Display for CircuitError<E> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            CircuitError::Open => write!(f, "circuit is open"),
            CircuitError::Inner(e) => write!(f, "{e}"),
        }
    }
}

impl<E: fmt::Debug + fmt::Display> std::error::Error for CircuitError<E> {}

/// Permission for one call, from [`CircuitBreaker::allow_request`]. Give it
/// back with the outcome; it cannot be copied, so each call counts once.
#[derive(Debug, PartialEq, Eq)]
#[must_use = "a trial whose outcome is never recorded keeps the breaker half open"]
pub struct Permit {
    period: u64,
}

/// A circuit breaker with an injected clock.
///
/// ```
/// use designpatterns::microservices::circuitbreaker::*;
/// let clock = ManualClock::new(0);
/// let mut breaker = CircuitBreaker::new(2, 1_000, clock.clone());
/// let fail = || Err::<(), _>("boom");
/// let _ = breaker.call(fail);
/// let _ = breaker.call(fail);
/// assert_eq!(breaker.state(), CircuitState::Open);
/// assert_eq!(breaker.call(|| Ok::<_, &str>(1)), Err(CircuitError::Open));
/// clock.advance(1_000);
/// assert_eq!(breaker.call(|| Ok::<_, &str>(1)), Ok(1));
/// assert_eq!(breaker.state(), CircuitState::Closed);
/// ```
#[derive(Debug, Clone)]
pub struct CircuitBreaker<C: Clock> {
    clock: C,
    failure_threshold: u32,
    reset_timeout_ms: u64,
    state: CircuitState,
    consecutive_failures: u32,
    opened_at_ms: u64,
    period: u64, // counts state changes; see `enter`
}

impl<C: Clock> CircuitBreaker<C> {
    /// A closed breaker that opens after `failure_threshold` consecutive
    /// failures and allows a trial call `reset_timeout_ms` after opening.
    /// A threshold of 0 is treated as 1 (it cannot open before any failure).
    pub fn new(failure_threshold: u32, reset_timeout_ms: u64, clock: C) -> Self {
        CircuitBreaker {
            clock,
            failure_threshold: failure_threshold.max(1),
            reset_timeout_ms,
            state: CircuitState::Closed,
            consecutive_failures: 0,
            opened_at_ms: 0,
            period: 0,
        }
    }

    /// The state as of the last call. (An OPEN breaker whose timeout has
    /// passed still reports OPEN until the next call asks to go through.)
    pub fn state(&self) -> CircuitState {
        self.state
    }

    /// Consecutive failures counted while CLOSED.
    pub fn consecutive_failures(&self) -> u32 {
        self.consecutive_failures
    }

    /// Asks permission for one call; `None` means the call must be rejected.
    /// Moves OPEN to HALF_OPEN when the reset timeout has passed: that call is
    /// the trial, and until its outcome is recorded nobody else gets a permit.
    ///
    /// With [`record_success`](Self::record_success) and
    /// [`record_failure`](Self::record_failure) this is [`call`](Self::call)
    /// taken apart, for code that cannot hold `&mut self` while the operation
    /// runs (an `await` in between, for example).
    pub fn allow_request(&mut self) -> Option<Permit> {
        match self.state {
            CircuitState::HalfOpen => return None, // the trial is still running
            CircuitState::Open => {
                let elapsed = self.clock.now_ms().saturating_sub(self.opened_at_ms);
                if elapsed < self.reset_timeout_ms {
                    return None;
                }
                self.enter(CircuitState::HalfOpen);
            }
            CircuitState::Closed => {}
        }
        Some(Permit {
            period: self.period,
        })
    }

    /// Records a successful call: forget past failures, and close after a trial.
    pub fn record_success(&mut self, permit: Permit) {
        if permit.period != self.period {
            return; // started before the breaker changed state: old news
        }
        self.consecutive_failures = 0;
        if self.state == CircuitState::HalfOpen {
            self.enter(CircuitState::Closed);
        }
    }

    /// Records a failed call.
    pub fn record_failure(&mut self, permit: Permit) {
        if permit.period != self.period {
            return;
        }
        if self.state == CircuitState::Closed {
            self.consecutive_failures += 1;
            if self.consecutive_failures < self.failure_threshold {
                return;
            }
        }
        // Threshold reached, or the trial failed (one bad trial is enough):
        // OPEN, with a fresh timeout.
        self.enter(CircuitState::Open);
        self.opened_at_ms = self.clock.now_ms();
    }

    fn enter(&mut self, state: CircuitState) {
        self.state = state;
        self.period += 1; // permits given out in an earlier period no longer count
    }

    /// Runs `operation` through the breaker. A panic in it counts as a failure
    /// and carries on up.
    ///
    /// # Errors
    /// [`CircuitError::Open`] without running `operation` while open;
    /// [`CircuitError::Inner`] when `operation` itself fails.
    pub fn call<T, E>(
        &mut self,
        operation: impl FnOnce() -> Result<T, E>,
    ) -> Result<T, CircuitError<E>> {
        let permit = self.allow_request().ok_or(CircuitError::Open)?;
        let mut running = Running {
            breaker: self,
            permit: Some(permit),
        };
        let result = operation();
        if result.is_ok() {
            running.succeed();
        }
        result.map_err(CircuitError::Inner)
    }
}

/// A call in flight. Dropping it without `succeed` records a failure, and
/// `Drop` also runs while a panic unwinds: a trial must always end.
struct Running<'a, C: Clock> {
    breaker: &'a mut CircuitBreaker<C>,
    permit: Option<Permit>,
}

impl<C: Clock> Running<'_, C> {
    fn succeed(&mut self) {
        if let Some(permit) = self.permit.take() {
            self.breaker.record_success(permit);
        }
    }
}

impl<C: Clock> Drop for Running<'_, C> {
    fn drop(&mut self) {
        if let Some(permit) = self.permit.take() {
            self.breaker.record_failure(permit);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ok() -> Result<u8, &'static str> {
        Ok(1)
    }
    fn fail() -> Result<u8, &'static str> {
        Err("down")
    }

    #[test]
    fn stays_closed_below_threshold() {
        let mut b = CircuitBreaker::new(3, 100, ManualClock::new(0));
        let _ = b.call(fail);
        let _ = b.call(fail);
        assert_eq!(b.state(), CircuitState::Closed);
        assert_eq!(b.consecutive_failures(), 2);
    }

    #[test]
    fn opens_at_threshold_and_rejects_without_calling() {
        let mut b = CircuitBreaker::new(2, 100, ManualClock::new(0));
        assert_eq!(b.call(fail), Err(CircuitError::Inner("down")));
        assert_eq!(b.call(fail), Err(CircuitError::Inner("down")));
        assert_eq!(b.state(), CircuitState::Open);
        let mut ran = false;
        let result = b.call(|| {
            ran = true;
            ok()
        });
        assert_eq!(result, Err(CircuitError::Open));
        assert!(!ran, "an open breaker must not run the operation");
    }

    #[test]
    fn success_resets_the_count() {
        let mut b = CircuitBreaker::new(2, 100, ManualClock::new(0));
        let _ = b.call(fail);
        let _ = b.call(ok);
        let _ = b.call(fail);
        assert_eq!(b.state(), CircuitState::Closed);
    }

    #[test]
    fn half_open_success_closes() {
        let clock = ManualClock::new(0);
        let mut b = CircuitBreaker::new(1, 100, clock.clone());
        let _ = b.call(fail);
        clock.advance(99);
        assert_eq!(b.call(ok), Err(CircuitError::Open));
        clock.advance(1);
        assert_eq!(b.call(ok), Ok(1));
        assert_eq!(b.state(), CircuitState::Closed);
    }

    #[test]
    fn half_open_failure_reopens_and_restarts_timer() {
        let clock = ManualClock::new(0);
        let mut b = CircuitBreaker::new(5, 100, clock.clone());
        for _ in 0..5 {
            let _ = b.call(fail);
        }
        clock.set(100);
        assert_eq!(b.call(fail), Err(CircuitError::Inner("down")));
        assert_eq!(b.state(), CircuitState::Open);
        clock.set(199);
        assert_eq!(b.call(ok), Err(CircuitError::Open));
        clock.set(200);
        assert_eq!(b.call(ok), Ok(1));
    }

    #[test]
    fn allow_request_moves_to_half_open() {
        let clock = ManualClock::new(10);
        let mut b = CircuitBreaker::new(1, 5, clock.clone());
        let permit = b.allow_request().unwrap();
        b.record_failure(permit);
        assert_eq!(b.allow_request(), None);
        clock.advance(5);
        let trial = b.allow_request().unwrap();
        assert_eq!(b.state(), CircuitState::HalfOpen);
        assert_eq!(CircuitState::HalfOpen.to_string(), "HALF_OPEN");
        b.record_success(trial);
        assert_eq!(b.state(), CircuitState::Closed);
    }

    #[test]
    fn zero_threshold_behaves_like_one() {
        let mut b = CircuitBreaker::new(0, 10, ManualClock::new(0));
        assert_eq!(b.state(), CircuitState::Closed);
        let _ = b.call(fail);
        assert_eq!(b.state(), CircuitState::Open);
    }

    #[test]
    fn system_clock_moves_forward() {
        let clock = SystemClock::new();
        let a = clock.now_ms();
        assert!(clock.now_ms() >= a);
    }
}
