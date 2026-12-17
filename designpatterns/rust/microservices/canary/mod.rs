//! # Canary Release
//!
//! A new version (the canary) gets a growing share of users and is rolled
//! back automatically when its error rate is too high.
//!
//! Users are split by [`stable_bucket`] of their id (FNV-1a 32-bit, see
//! `stable_hash.rs`): a user is on the canary when their bucket is below the
//! current percentage. Buckets never change, so a user keeps their version
//! from request to request, and a user who saw the canary at 5 % still sees
//! it at 25 % (the canary group only grows).
//!
//! The percentage moves through [`CANARY_STAGES`] with
//! [`CanaryRelease::promote`]. Each stage starts with fresh metrics; when the
//! canary's error rate in the stage exceeds `threshold_per_mille` (after at
//! least `min_requests` canary requests) the release rolls back to 0 % by
//! itself. The rate is compared in integers,
//! `errors * 1000 > threshold * requests`, so there is no division and no
//! rounding. Behaviour matches `designpatterns/fixtures/regression/canary.json`.
//!
//! Author: Animesh Kumar Dubey

mod stable_hash;

pub use stable_hash::{fnv1a32, stable_bucket, FNV_OFFSET_BASIS, FNV_PRIME};

use std::fmt;

use crate::microservices::apigateway::{Request, Response, ServiceHandler};

/// Percentages a release moves through, in order.
pub const CANARY_STAGES: [u32; 5] = [1, 5, 25, 50, 100];
/// Name of the current version.
pub const STABLE: &str = "stable";
/// Name of the new version.
pub const CANARY: &str = "canary";

/// Lifecycle of one release.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CanaryState {
    /// Created, 0 %.
    Pending,
    /// Between 1 and 50 %, watched.
    Running,
    /// 100 %: the canary has replaced stable and is no longer watched.
    Complete,
    /// Back to 0 %, by hand or automatically; final.
    RolledBack,
}

impl CanaryState {
    /// The fixture spelling: `PENDING`, `RUNNING`, `COMPLETE`, `ROLLED_BACK`.
    pub fn as_str(self) -> &'static str {
        match self {
            CanaryState::Pending => "PENDING",
            CanaryState::Running => "RUNNING",
            CanaryState::Complete => "COMPLETE",
            CanaryState::RolledBack => "ROLLED_BACK",
        }
    }
}

impl fmt::Display for CanaryState {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Invalid settings, an unknown version, or a step the current state forbids.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CanaryError {
    /// `threshold_per_mille` above 1000 or `min_requests` of 0.
    InvalidConfig,
    /// Promote after `Complete` or `RolledBack` (start a new release).
    Finished(CanaryState),
    /// Rollback of a release that is already rolled back.
    AlreadyRolledBack,
    /// A version other than `stable` or `canary`.
    UnknownVersion(String),
}

impl fmt::Display for CanaryError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            CanaryError::InvalidConfig => {
                f.write_str("threshold must be in 0..=1000 and min_requests >= 1")
            }
            CanaryError::Finished(state) => write!(f, "cannot promote a release that is {state}"),
            CanaryError::AlreadyRolledBack => f.write_str("already rolled back"),
            CanaryError::UnknownVersion(v) => write!(f, "unknown version {v:?}"),
        }
    }
}

impl std::error::Error for CanaryError {}

/// Requests and failed requests (status >= 500) of one version.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct VersionMetrics {
    /// Requests recorded.
    pub requests: u64,
    /// Failed requests recorded.
    pub errors: u64,
}

impl VersionMetrics {
    fn add(&mut self, ok: bool) {
        self.requests += 1;
        if !ok {
            self.errors += 1;
        }
    }
}

/// Routes users between `stable` and `canary` and watches the canary.
///
/// ```
/// use designpatterns::microservices::apigateway::{Request, Response};
/// use designpatterns::microservices::canary::{stable_bucket, CanaryRelease, CanaryState};
///
/// let mut release = CanaryRelease::new(
///     |_: &Request| Response::new(200, "v1"),
///     |_: &Request| Response::new(500, "v2"),
///     50, // per mille
///     1,
/// ).unwrap();
/// release.promote().unwrap();                   // 1 %
/// assert_eq!(stable_bucket("user-1"), 0);       // so user-1 is in the first 1 %
/// assert_eq!(release.route("user-1"), "canary");
/// release.serve("user-1", &Request::new("GET", "/")); // 1 error in 1 request > 5 %
/// assert_eq!((release.state(), release.percent()), (CanaryState::RolledBack, 0));
/// ```
pub struct CanaryRelease {
    stable: ServiceHandler,
    canary: ServiceHandler,
    threshold: u64,
    min_requests: u64,
    percent: u32,
    state: CanaryState,
    stable_totals: VersionMetrics,
    canary_totals: VersionMetrics,
    /// The canary in the current stage: what the rollback rule judges.
    stage: VersionMetrics,
}

impl fmt::Debug for CanaryRelease {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("CanaryRelease")
            .field("percent", &self.percent)
            .field("state", &self.state)
            .field("stage", &self.stage)
            .finish_non_exhaustive()
    }
}

impl CanaryRelease {
    /// A `Pending` release at 0 %. `threshold_per_mille` (0..=1000, 50 = 5 %)
    /// is the highest tolerated canary error rate; `min_requests` (>= 1)
    /// canary requests are needed in a stage before the rate is judged.
    pub fn new(
        stable: impl FnMut(&Request) -> Response + 'static,
        canary: impl FnMut(&Request) -> Response + 'static,
        threshold_per_mille: u32,
        min_requests: u32,
    ) -> Result<Self, CanaryError> {
        if threshold_per_mille > 1000 || min_requests < 1 {
            return Err(CanaryError::InvalidConfig);
        }
        Ok(CanaryRelease {
            stable: Box::new(stable),
            canary: Box::new(canary),
            threshold: u64::from(threshold_per_mille),
            min_requests: u64::from(min_requests),
            percent: 0,
            state: CanaryState::Pending,
            stable_totals: VersionMetrics::default(),
            canary_totals: VersionMetrics::default(),
            stage: VersionMetrics::default(),
        })
    }

    /// Share of users (0..=100) routed to the canary.
    pub fn percent(&self) -> u32 {
        self.percent
    }

    /// Where the release is in its lifecycle.
    pub fn state(&self) -> CanaryState {
        self.state
    }

    /// Moves to the next stage, resets the stage metrics and returns the new
    /// percentage.
    pub fn promote(&mut self) -> Result<u32, CanaryError> {
        if matches!(self.state, CanaryState::Complete | CanaryState::RolledBack) {
            return Err(CanaryError::Finished(self.state));
        }
        self.percent = CANARY_STAGES
            .into_iter()
            .find(|&s| s > self.percent)
            .expect("below 100 there is always a next stage");
        self.state = if self.percent == 100 {
            CanaryState::Complete
        } else {
            CanaryState::Running
        };
        self.stage = VersionMetrics::default();
        Ok(self.percent)
    }

    /// Sends everybody back to stable.
    pub fn rollback(&mut self) -> Result<(), CanaryError> {
        if self.state == CanaryState::RolledBack {
            return Err(CanaryError::AlreadyRolledBack);
        }
        self.percent = 0;
        self.state = CanaryState::RolledBack;
        Ok(())
    }

    /// [`CANARY`] or [`STABLE`] for this user at the current percentage.
    pub fn route(&self, user_id: &str) -> &'static str {
        if stable_bucket(user_id) < self.percent {
            CANARY
        } else {
            STABLE
        }
    }

    /// Counts one outcome; a canary failure may roll the release back.
    pub fn record(&mut self, version: &str, ok: bool) -> Result<(), CanaryError> {
        match version {
            STABLE => {
                // Stable errors are not the canary's fault.
                self.stable_totals.add(ok);
                Ok(())
            }
            CANARY => {
                self.canary_totals.add(ok);
                self.stage.add(ok);
                let VersionMetrics { requests, errors } = self.stage;
                // Only a running release is judged: at 100 % the canary *is* the new stable.
                if self.state == CanaryState::Running
                    && requests >= self.min_requests
                    && errors * 1000 > self.threshold * requests
                {
                    self.rollback()?;
                }
                Ok(())
            }
            other => Err(CanaryError::UnknownVersion(other.to_string())),
        }
    }

    /// Routes the user, calls that version, records `status < 500` and
    /// returns the response.
    pub fn serve(&mut self, user_id: &str, request: &Request) -> Response {
        let version = self.route(user_id);
        let response = if version == CANARY {
            (self.canary)(request)
        } else {
            (self.stable)(request)
        };
        self.record(version, response.status < 500)
            .expect("route() only returns known versions");
        response
    }

    /// Cumulative metrics of `version`.
    pub fn metrics(&self, version: &str) -> Result<VersionMetrics, CanaryError> {
        match version {
            STABLE => Ok(self.stable_totals),
            CANARY => Ok(self.canary_totals),
            other => Err(CanaryError::UnknownVersion(other.to_string())),
        }
    }

    /// The canary's metrics in the current stage.
    pub fn stage_metrics(&self) -> VersionMetrics {
        self.stage
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn release(threshold: u32, min_requests: u32) -> CanaryRelease {
        CanaryRelease::new(
            |_: &Request| Response::new(200, "stable"),
            |_: &Request| Response::new(200, "canary"),
            threshold,
            min_requests,
        )
        .unwrap()
    }

    fn users(n: usize) -> Vec<String> {
        (1..=n).map(|i| format!("user-{i}")).collect()
    }

    #[test]
    fn fnv1a32_known_vectors() {
        assert_eq!(fnv1a32(""), 2_166_136_261);
        assert_eq!(fnv1a32("a"), 3_826_002_220);
        assert_eq!(fnv1a32("foobar"), 3_214_735_720);
        assert_eq!(fnv1a32("user-1"), 4_115_888_500);
    }

    #[test]
    fn buckets_are_in_range_and_stable() {
        for u in users(200) {
            let b = stable_bucket(&u);
            assert!(b < 100);
            assert_eq!(stable_bucket(&u), b);
        }
    }

    #[test]
    fn promotion_walks_the_stages() {
        let mut r = release(50, 1);
        assert_eq!((r.state(), r.percent()), (CanaryState::Pending, 0));
        let mut seen = Vec::new();
        while r.state() != CanaryState::Complete {
            seen.push(r.promote().unwrap());
        }
        assert_eq!(seen, CANARY_STAGES);
        assert_eq!(
            r.promote(),
            Err(CanaryError::Finished(CanaryState::Complete))
        );
        assert_eq!(r.route("anyone"), CANARY);
    }

    #[test]
    fn share_roughly_follows_the_percentage() {
        let mut r = release(50, 1);
        for _ in 0..3 {
            r.promote().unwrap(); // 25 %
        }
        let on = users(1000).iter().filter(|u| r.route(u) == CANARY).count();
        assert!((180..320).contains(&on), "{on} of 1000");
    }

    #[test]
    fn canary_group_only_grows() {
        let mut r = release(50, 1);
        let mut before: Vec<String> = Vec::new();
        for _ in 0..4 {
            r.promote().unwrap();
            let now: Vec<String> = users(300)
                .into_iter()
                .filter(|u| r.route(u) == CANARY)
                .collect();
            assert!(before.iter().all(|u| now.contains(u)));
            before = now;
        }
    }

    #[test]
    fn automatic_rollback_above_the_threshold() {
        let mut r = release(100, 10);
        r.promote().unwrap();
        for i in 0..9 {
            r.record(CANARY, i != 0).unwrap();
        }
        assert_eq!(
            r.state(),
            CanaryState::Running,
            "not judged before min_requests"
        );
        r.record(CANARY, false).unwrap(); // 2 in 10 = 200 per mille > 100
        assert_eq!((r.state(), r.percent()), (CanaryState::RolledBack, 0));
        assert_eq!(
            r.metrics(CANARY),
            Ok(VersionMetrics {
                requests: 10,
                errors: 2
            })
        );
    }

    #[test]
    fn stable_errors_never_count() {
        let mut r = release(0, 1);
        r.promote().unwrap();
        r.record(STABLE, false).unwrap();
        assert_eq!(r.state(), CanaryState::Running);
        assert_eq!(r.stage_metrics(), VersionMetrics::default());
    }

    #[test]
    fn manual_rollback_is_terminal() {
        let mut r = release(50, 1);
        r.rollback().unwrap();
        assert_eq!(r.rollback(), Err(CanaryError::AlreadyRolledBack));
        assert_eq!(
            r.promote(),
            Err(CanaryError::Finished(CanaryState::RolledBack))
        );
    }

    #[test]
    fn serve_routes_records_and_rolls_back() {
        let mut r = CanaryRelease::new(
            |_: &Request| Response::new(200, "stable"),
            |_: &Request| Response::new(500, "canary"),
            0,
            1,
        )
        .unwrap();
        r.promote().unwrap(); // 1 %: user-1 (bucket 0) is on the canary
        let req = Request::new("GET", "/");
        assert_eq!(r.serve("user-2", &req).body, "stable");
        assert_eq!(r.serve("user-1", &req).status, 500);
        assert_eq!(r.state(), CanaryState::RolledBack);
        assert_eq!(r.serve("user-1", &req).body, "stable");
        assert_eq!(
            r.metrics(STABLE),
            Ok(VersionMetrics {
                requests: 2,
                errors: 0
            })
        );
    }

    #[test]
    fn invalid_settings_and_unknown_versions() {
        let ok = |_: &Request| Response::new(200, "");
        assert!(matches!(
            CanaryRelease::new(ok, ok, 1001, 1),
            Err(CanaryError::InvalidConfig)
        ));
        assert!(matches!(
            CanaryRelease::new(ok, ok, 50, 0),
            Err(CanaryError::InvalidConfig)
        ));
        let mut r = release(50, 1);
        assert_eq!(
            r.record("beta", true),
            Err(CanaryError::UnknownVersion("beta".to_string()))
        );
        assert!(r.metrics("beta").is_err());
    }

    #[test]
    fn state_strings() {
        let all = [
            CanaryState::Pending,
            CanaryState::Running,
            CanaryState::Complete,
            CanaryState::RolledBack,
        ];
        let names: Vec<_> = all.iter().map(|s| s.to_string()).collect();
        assert_eq!(names, ["PENDING", "RUNNING", "COMPLETE", "ROLLED_BACK"]);
    }
}
