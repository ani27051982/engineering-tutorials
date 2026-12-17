//! # Health Check (liveness vs readiness)
//!
//! The platform asks a service two different questions:
//!
//! * **Liveness** (`/health/live`): "is this process itself broken?" A
//!   failing liveness probe makes the orchestrator *restart* the instance.
//!   It must never look at dependencies: if the database is down, restarting
//!   every instance fixes nothing and turns an outage into a restart storm.
//! * **Readiness** (`/health/ready`): "can this instance serve requests right
//!   now?" It runs one check per component and aggregates:
//!
//! ```text
//! any critical component DOWN  -> DOWN      (HTTP 503: take me out of the load balancer)
//! else any component DOWN      -> DEGRADED  (HTTP 200: serve without the optional feature)
//! else                         -> UP        (HTTP 200)
//! ```
//!
//! A check that fails (returns `Err`) counts as DOWN with the error as its
//! details: one broken check never breaks the endpoint. Checks can be
//! expensive and probes come every few seconds, so each component's result
//! is cached for `ttl_ms` on the injected [`Clock`]. Behaviour matches
//! `designpatterns/fixtures/regression/healthcheck.json`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

pub use crate::microservices::circuitbreaker::{Clock, ManualClock};

/// Health of a component or of the whole service.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HealthStatus {
    /// Healthy.
    Up,
    /// Serving, but an optional (non-critical) component is down.
    Degraded,
    /// Not able to serve.
    Down,
}

impl HealthStatus {
    /// Upper-case name used in the fixtures, e.g. `"DEGRADED"`.
    pub fn as_str(self) -> &'static str {
        match self {
            HealthStatus::Up => "UP",
            HealthStatus::Degraded => "DEGRADED",
            HealthStatus::Down => "DOWN",
        }
    }
}

impl fmt::Display for HealthStatus {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// One check's answer: UP or DOWN with free-text details.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CheckResult {
    /// `Up` or `Down` (a `Degraded` answer from a check is treated as `Down`).
    pub status: HealthStatus,
    /// Why, for humans and dashboards.
    pub details: String,
}

impl CheckResult {
    /// A healthy result.
    pub fn up(details: &str) -> Self {
        CheckResult {
            status: HealthStatus::Up,
            details: details.to_string(),
        }
    }

    /// An unhealthy result; `details` says why.
    pub fn down(details: &str) -> Self {
        CheckResult {
            status: HealthStatus::Down,
            details: details.to_string(),
        }
    }
}

/// A component's latest result as shown in a report.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ComponentHealth {
    /// Component name.
    pub name: String,
    /// `Up` or `Down`.
    pub status: HealthStatus,
    /// Whether a DOWN here makes the whole service DOWN.
    pub critical: bool,
    /// The check's details.
    pub details: String,
}

/// What a probe endpoint returns.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HealthReport {
    /// Overall status.
    pub status: HealthStatus,
    /// 200 or 503.
    pub http_status: u16,
    /// Per component, by name (empty for liveness).
    pub components: BTreeMap<String, ComponentHealth>,
}

/// Invalid registrations.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HealthError {
    /// The component name was empty.
    EmptyName,
    /// A component with this name is already registered.
    DuplicateName(String),
}

impl fmt::Display for HealthError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            HealthError::EmptyName => write!(f, "component name must not be empty"),
            HealthError::DuplicateName(n) => write!(f, "component {n:?} already registered"),
        }
    }
}

impl std::error::Error for HealthError {}

type Check<'a> = Box<dyn FnMut() -> Result<CheckResult, String> + 'a>;

struct Component<'a> {
    critical: bool,
    check: Check<'a>,
    last: Option<(CheckResult, u64)>,
}

/// Registry of component checks plus the liveness and readiness probes.
///
/// ```
/// use designpatterns::microservices::healthcheck::*;
/// let mut health = HealthChecker::new(ManualClock::new(0), 0);
/// health.register("database", true, || Ok(CheckResult::up("")))?;
/// health.register("recommendations", false, || Err("timeout".to_string()))?;
/// let ready = health.readiness();
/// assert_eq!((ready.status, ready.http_status), (HealthStatus::Degraded, 200));
/// assert_eq!(health.liveness().http_status, 200);
/// # Ok::<(), HealthError>(())
/// ```
pub struct HealthChecker<'a, C: Clock> {
    clock: C,
    ttl_ms: u64,
    liveness_probe: Check<'a>,
    components: BTreeMap<String, Component<'a>>,
}

impl<'a, C: Clock> HealthChecker<'a, C> {
    /// A checker whose component results are reused for `ttl_ms` (0 = never
    /// cached). The liveness probe defaults to "always UP": a process that
    /// can answer is alive.
    pub fn new(clock: C, ttl_ms: u64) -> Self {
        HealthChecker {
            clock,
            ttl_ms,
            liveness_probe: Box::new(|| Ok(CheckResult::up(""))),
            components: BTreeMap::new(),
        }
    }

    /// Replaces the liveness probe ("is the process itself healthy?").
    pub fn with_liveness_probe(
        mut self,
        probe: impl FnMut() -> Result<CheckResult, String> + 'a,
    ) -> Self {
        self.liveness_probe = Box::new(probe);
        self
    }

    /// Adds a component.
    ///
    /// # Errors
    /// [`HealthError::EmptyName`] or [`HealthError::DuplicateName`].
    pub fn register(
        &mut self,
        name: &str,
        critical: bool,
        check: impl FnMut() -> Result<CheckResult, String> + 'a,
    ) -> Result<(), HealthError> {
        if name.is_empty() {
            return Err(HealthError::EmptyName);
        }
        if self.components.contains_key(name) {
            return Err(HealthError::DuplicateName(name.to_string()));
        }
        self.components.insert(
            name.to_string(),
            Component {
                critical,
                check: Box::new(check),
                last: None,
            },
        );
        Ok(())
    }

    /// Runs only the liveness probe: never the component checks, never cached.
    pub fn liveness(&mut self) -> HealthReport {
        let (status, http_status) = match run(&mut self.liveness_probe).status {
            HealthStatus::Up => (HealthStatus::Up, 200),
            _ => (HealthStatus::Down, 503),
        };
        HealthReport {
            status,
            http_status,
            components: BTreeMap::new(),
        }
    }

    /// Runs (or reuses) every component check, in name order, and aggregates.
    pub fn readiness(&mut self) -> HealthReport {
        let now = self.clock.now_ms();
        let mut components = BTreeMap::new();
        for (name, component) in &mut self.components {
            // At exactly ttl_ms the check runs again (`<`, not `<=`).
            let fresh = matches!(&component.last,
                Some((_, at)) if now.saturating_sub(*at) < self.ttl_ms);
            if !fresh {
                component.last = Some((run(&mut component.check), now));
            }
            let (result, _) = component.last.as_ref().expect("set above");
            components.insert(
                name.clone(),
                ComponentHealth {
                    name: name.clone(),
                    status: result.status,
                    critical: component.critical,
                    details: result.details.clone(),
                },
            );
        }
        let down = components
            .values()
            .filter(|c| c.status == HealthStatus::Down);
        let (status, http_status) = if down.clone().any(|c| c.critical) {
            (HealthStatus::Down, 503)
        } else if down.count() > 0 {
            // Still 200: the instance can serve its core traffic, so the load
            // balancer should keep it; dashboards see DEGRADED.
            (HealthStatus::Degraded, 200)
        } else {
            (HealthStatus::Up, 200)
        };
        HealthReport {
            status,
            http_status,
            components,
        }
    }
}

/// Runs one check; an `Err` is a DOWN result, never a broken endpoint.
fn run(check: &mut Check<'_>) -> CheckResult {
    match check() {
        Err(e) => CheckResult::down(&format!("check failed: {e}")),
        // A single check answers UP or DOWN; DEGRADED only describes the aggregate.
        Ok(r) if r.status == HealthStatus::Degraded => CheckResult::down(&r.details),
        Ok(r) => r,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    #[test]
    fn aggregates_up_degraded_and_down() {
        let db_up = Cell::new(true);
        let recs_up = Cell::new(true);
        let mut h = HealthChecker::new(ManualClock::new(0), 0);
        h.register("database", true, || {
            Ok(if db_up.get() {
                CheckResult::up("")
            } else {
                CheckResult::down("refused")
            })
        })
        .unwrap();
        h.register("recommendations", false, || {
            Ok(if recs_up.get() {
                CheckResult::up("")
            } else {
                CheckResult::down("slow")
            })
        })
        .unwrap();
        assert_eq!(h.readiness().status, HealthStatus::Up);
        recs_up.set(false);
        let r = h.readiness();
        assert_eq!((r.status, r.http_status), (HealthStatus::Degraded, 200));
        db_up.set(false);
        let r = h.readiness();
        assert_eq!((r.status, r.http_status), (HealthStatus::Down, 503));
        assert_eq!(r.components["database"].details, "refused");
        assert!(r.components["database"].critical);
        assert_eq!(h.liveness().http_status, 200);
    }

    #[test]
    fn failing_check_is_down_with_the_error_as_details() {
        let mut h = HealthChecker::new(ManualClock::new(0), 0);
        h.register("payments-api", true, || Err("connection reset".into()))
            .unwrap();
        let r = h.readiness();
        assert_eq!(r.status, HealthStatus::Down);
        assert_eq!(
            r.components["payments-api"].details,
            "check failed: connection reset"
        );
    }

    #[test]
    fn results_are_cached_for_the_ttl() {
        let clock = ManualClock::new(0);
        let runs = Cell::new(0);
        let mut h = HealthChecker::new(clock.clone(), 1000);
        h.register("database", true, || {
            runs.set(runs.get() + 1);
            Ok(CheckResult::up(""))
        })
        .unwrap();
        h.readiness();
        clock.set(999);
        h.readiness();
        assert_eq!(runs.get(), 1);
        clock.set(1000);
        h.readiness();
        assert_eq!(runs.get(), 2);
    }

    #[test]
    fn liveness_uses_only_its_probe() {
        let runs = Cell::new(0);
        let mut h = HealthChecker::new(ManualClock::new(0), 0)
            .with_liveness_probe(|| Ok(CheckResult::down("deadlocked")));
        h.register("database", true, || {
            runs.set(runs.get() + 1);
            Ok(CheckResult::up(""))
        })
        .unwrap();
        let r = h.liveness();
        assert_eq!((r.status, r.http_status), (HealthStatus::Down, 503));
        assert!(r.components.is_empty());
        assert_eq!(runs.get(), 0);
    }

    #[test]
    fn registration_errors_and_empty_service() {
        let mut h = HealthChecker::new(ManualClock::new(0), 0);
        assert_eq!(
            h.register("", true, || Ok(CheckResult::up(""))),
            Err(HealthError::EmptyName)
        );
        h.register("db", true, || Ok(CheckResult::up(""))).unwrap();
        assert_eq!(
            h.register("db", false, || Ok(CheckResult::up(""))),
            Err(HealthError::DuplicateName("db".into()))
        );
        let mut empty = HealthChecker::new(ManualClock::new(0), 0);
        assert_eq!(empty.readiness().status, HealthStatus::Up);
        assert_eq!(HealthStatus::Degraded.to_string(), "DEGRADED");
    }

    #[test]
    fn a_degraded_answer_from_one_check_counts_as_down() {
        let mut h = HealthChecker::new(ManualClock::new(0), 0);
        h.register("cache", false, || {
            Ok(CheckResult {
                status: HealthStatus::Degraded,
                details: "slow".into(),
            })
        })
        .unwrap();
        assert_eq!(h.readiness().components["cache"].status, HealthStatus::Down);
    }
}
