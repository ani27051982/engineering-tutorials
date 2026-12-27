//! # Retry with exponential backoff
//!
//! Transient failures (a dropped connection, a busy server) often succeed on
//! a second try. [`RetryPolicy`] re-runs an operation up to `max_attempts`
//! times and waits longer between each attempt:
//!
//! ```text
//! delay before retry i (i = 0, 1, 2, ...) = min(base * multiplier^i, max_delay)
//! ```
//!
//! With base 100 ms, multiplier 2 and a 300 ms cap the waits are 100, 200,
//! 300, 300... There is **no wait after the last attempt**: sleeping and then
//! giving up anyway only delays the error.
//!
//! The wait is done by an injected [`Sleeper`], so tests record the delays
//! instead of really sleeping (`designpatterns/fixtures/regression/retry.json`).
//! An optional jitter hook can randomise delays; it defaults to none so the
//! schedule stays deterministic. In production, jitter stops many clients
//! from retrying in lock-step and hammering a recovering server together.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Something that can wait. Implemented for any `FnMut(u64)` closure too.
pub trait Sleeper {
    /// Waits `ms` milliseconds (or pretends to).
    fn sleep(&mut self, ms: u64);
}

/// Really sleeps the current thread.
#[derive(Debug, Default, Clone, Copy)]
pub struct ThreadSleeper;

impl Sleeper for ThreadSleeper {
    fn sleep(&mut self, ms: u64) {
        std::thread::sleep(std::time::Duration::from_millis(ms));
    }
}

/// Records requested delays and returns immediately. For tests.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct RecordingSleeper {
    /// Every delay asked for, in order.
    pub delays: Vec<u64>,
}

impl RecordingSleeper {
    /// An empty recorder.
    pub fn new() -> Self {
        Self::default()
    }
}

impl Sleeper for RecordingSleeper {
    fn sleep(&mut self, ms: u64) {
        self.delays.push(ms);
    }
}

impl<F: FnMut(u64)> Sleeper for F {
    fn sleep(&mut self, ms: u64) {
        self(ms)
    }
}

/// Invalid policy settings.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RetryConfigError {
    /// `max_attempts` was 0: the operation would never run.
    ZeroAttempts,
    /// `multiplier` was 0: every delay after the first would be 0.
    ZeroMultiplier,
}

impl fmt::Display for RetryConfigError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            RetryConfigError::ZeroAttempts => write!(f, "max_attempts must be at least 1"),
            RetryConfigError::ZeroMultiplier => write!(f, "multiplier must be at least 1"),
        }
    }
}

impl std::error::Error for RetryConfigError {}

/// The operation failed on every attempt (or with a non-retryable error).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RetryError<E> {
    /// How many times the operation ran.
    pub attempts: u32,
    /// The error from the last attempt.
    pub last_error: E,
}

impl<E: fmt::Display> fmt::Display for RetryError<E> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "gave up after {} attempt(s): {}",
            self.attempts, self.last_error
        )
    }
}

impl<E: fmt::Debug + fmt::Display> std::error::Error for RetryError<E> {}

/// Adds random-looking spread to a delay. Receives the capped delay, returns the delay to use.
pub type Jitter = Box<dyn Fn(u64) -> u64>;

/// Exponential backoff settings.
///
/// ```
/// use designpatterns::microservices::retry::*;
/// let policy = RetryPolicy::new(4, 100, 2, 300).unwrap();
/// let mut sleeper = RecordingSleeper::new();
/// let mut calls = 0;
/// let result = policy.execute(&mut sleeper, |_attempt| {
///     calls += 1;
///     if calls < 3 { Err("busy") } else { Ok("done") }
/// });
/// assert_eq!(result, Ok("done"));
/// assert_eq!(sleeper.delays, vec![100, 200]);
/// ```
pub struct RetryPolicy {
    max_attempts: u32,
    base_delay_ms: u64,
    multiplier: u64,
    max_delay_ms: u64,
    jitter: Option<Jitter>,
}

impl fmt::Debug for RetryPolicy {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("RetryPolicy")
            .field("max_attempts", &self.max_attempts)
            .field("base_delay_ms", &self.base_delay_ms)
            .field("multiplier", &self.multiplier)
            .field("max_delay_ms", &self.max_delay_ms)
            .field("jitter", &self.jitter.is_some())
            .finish()
    }
}

impl RetryPolicy {
    /// A policy with no jitter.
    ///
    /// # Errors
    /// [`RetryConfigError`] if `max_attempts` or `multiplier` is zero.
    pub fn new(
        max_attempts: u32,
        base_delay_ms: u64,
        multiplier: u64,
        max_delay_ms: u64,
    ) -> Result<Self, RetryConfigError> {
        if max_attempts == 0 {
            return Err(RetryConfigError::ZeroAttempts);
        }
        if multiplier == 0 {
            return Err(RetryConfigError::ZeroMultiplier);
        }
        Ok(RetryPolicy {
            max_attempts,
            base_delay_ms,
            multiplier,
            max_delay_ms,
            jitter: None,
        })
    }

    /// Adds a jitter hook, applied after the cap.
    pub fn with_jitter(mut self, jitter: impl Fn(u64) -> u64 + 'static) -> Self {
        self.jitter = Some(Box::new(jitter));
        self
    }

    /// Maximum number of times the operation runs.
    pub fn max_attempts(&self) -> u32 {
        self.max_attempts
    }

    /// The wait before retry number `retry_index` (0 = after the first failure),
    /// before jitter: `min(base * multiplier^i, max_delay)`.
    ///
    /// Uses checked arithmetic: `multiplier^i` overflows `u64` quickly
    /// (2^64), and an overflow must mean "very large, so use the cap", not a
    /// wrapped-around tiny number or a panic.
    pub fn delay_for(&self, retry_index: u32) -> u64 {
        if self.base_delay_ms == 0 {
            return 0; // no pause wanted, however large the factor gets
        }
        self.multiplier
            .checked_pow(retry_index)
            .and_then(|factor| self.base_delay_ms.checked_mul(factor))
            .map_or(self.max_delay_ms, |d| d.min(self.max_delay_ms))
    }

    /// Runs `operation` until it succeeds or attempts run out, retrying every error.
    /// The closure receives the attempt number, starting at 1.
    ///
    /// # Errors
    /// [`RetryError`] with the attempt count and the last error.
    pub fn execute<T, E>(
        &self,
        sleeper: &mut impl Sleeper,
        operation: impl FnMut(u32) -> Result<T, E>,
    ) -> Result<T, RetryError<E>> {
        self.execute_if(sleeper, |_| true, operation)
    }

    /// Like [`RetryPolicy::execute`], but stops at once on an error for which
    /// `is_retryable` returns `false` (e.g. "404 Not Found" or "circuit open":
    /// retrying cannot help, so do not waste the time).
    ///
    /// # Errors
    /// [`RetryError`] with the attempt count and the last error.
    pub fn execute_if<T, E>(
        &self,
        sleeper: &mut impl Sleeper,
        is_retryable: impl Fn(&E) -> bool,
        mut operation: impl FnMut(u32) -> Result<T, E>,
    ) -> Result<T, RetryError<E>> {
        let mut attempt = 0;
        loop {
            attempt += 1;
            match operation(attempt) {
                Ok(value) => return Ok(value),
                Err(e) => {
                    if attempt >= self.max_attempts || !is_retryable(&e) {
                        return Err(RetryError {
                            attempts: attempt,
                            last_error: e,
                        });
                    }
                    let delay = self.delay_for(attempt - 1);
                    let delay = self.jitter.as_ref().map_or(delay, |j| j(delay));
                    sleeper.sleep(delay);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn policy() -> RetryPolicy {
        RetryPolicy::new(4, 100, 2, 300).unwrap()
    }

    #[test]
    fn delays_grow_and_cap() {
        let p = policy();
        let delays: Vec<u64> = (0..5).map(|i| p.delay_for(i)).collect();
        assert_eq!(delays, vec![100, 200, 300, 300, 300]);
    }

    #[test]
    fn success_on_first_try_never_sleeps() {
        let mut s = RecordingSleeper::new();
        assert_eq!(policy().execute(&mut s, |_| Ok::<_, ()>(5)), Ok(5));
        assert!(s.delays.is_empty());
    }

    #[test]
    fn gives_up_without_sleeping_after_last_attempt() {
        let mut s = RecordingSleeper::new();
        let err = policy().execute(&mut s, Err::<(), _>).unwrap_err();
        assert_eq!(
            err,
            RetryError {
                attempts: 4,
                last_error: 4
            }
        );
        assert_eq!(s.delays, vec![100, 200, 300]);
    }

    #[test]
    fn non_retryable_error_stops_immediately() {
        let mut s = RecordingSleeper::new();
        let err = policy()
            .execute_if(&mut s, |e: &&str| *e != "fatal", |_| Err::<(), _>("fatal"))
            .unwrap_err();
        assert_eq!(err.attempts, 1);
        assert!(s.delays.is_empty());
    }

    #[test]
    fn jitter_hook_changes_delays() {
        let p = policy().with_jitter(|d| d / 2);
        let mut s = RecordingSleeper::new();
        let _ = p.execute(&mut s, |_| Err::<(), _>(()));
        assert_eq!(s.delays, vec![50, 100, 150]);
    }

    #[test]
    fn closures_are_sleepers() {
        let mut total = 0;
        let mut sleeper = |ms: u64| total += ms;
        let _ = policy().execute(&mut sleeper, |_| Err::<(), _>(()));
        assert_eq!(total, 600);
    }

    #[test]
    fn invalid_config_is_rejected() {
        assert_eq!(
            RetryPolicy::new(0, 1, 2, 3).unwrap_err(),
            RetryConfigError::ZeroAttempts
        );
        assert_eq!(
            RetryPolicy::new(1, 1, 0, 3).unwrap_err(),
            RetryConfigError::ZeroMultiplier
        );
    }

    #[test]
    fn huge_exponent_uses_the_cap() {
        let p = RetryPolicy::new(100, 1_000, 10, 60_000).unwrap();
        assert_eq!(p.delay_for(90), 60_000);
    }
}
