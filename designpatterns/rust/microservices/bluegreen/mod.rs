//! # Blue/Green Deployment
//!
//! Two identical environments, one live, and an atomic switch between them.
//! Blue and green run side by side; one takes all traffic, the other is idle.
//! A release goes like this:
//!
//! 1. [`BlueGreenDeployment::deploy`] the new version to the idle environment
//!    (users see nothing);
//! 2. [`BlueGreenDeployment::begin_switch`] health-checks it (`GET /health`
//!    must answer 200) and refuses an empty or unhealthy one;
//! 3. [`BlueGreenDeployment::complete_switch`] flips the router in one
//!    assignment, so no request ever sees a half-switched state;
//! 4. if anything looks wrong, [`BlueGreenDeployment::rollback`] flips straight
//!    back: the old version is still running on the other side, so rollback
//!    is instant and needs no health check.
//!
//! While a switch is in progress, deploying, starting a second switch or
//! rolling back is an error. Behaviour matches
//! `designpatterns/fixtures/regression/bluegreen.json`.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

use crate::microservices::apigateway::{Request, Response, ServiceHandler};

/// Name of the environment that is live at the start.
pub const BLUE: &str = "blue";
/// Name of the environment that is idle at the start.
pub const GREEN: &str = "green";
/// Path a healthy version answers with 200, unless changed with
/// [`BlueGreenDeployment::with_health_path`].
pub const DEFAULT_HEALTH_PATH: &str = "/health";

/// A deploy, switch or rollback that is not allowed right now.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DeploymentError {
    /// Deploy, a second switch or a rollback during a switch.
    SwitchInProgress,
    /// Complete or abort without a switch in progress.
    NoSwitch,
    /// The idle environment is empty.
    NothingDeployed(&'static str),
    /// The idle environment failed its health check.
    Unhealthy {
        /// Environment name.
        env: &'static str,
        /// Version deployed there.
        version: String,
    },
    /// Never switched, or the target was overwritten by a deploy.
    NoRollbackTarget,
    /// A name other than `blue` or `green`.
    UnknownEnvironment(String),
}

impl fmt::Display for DeploymentError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            DeploymentError::SwitchInProgress => f.write_str("a switch is in progress"),
            DeploymentError::NoSwitch => f.write_str("no switch in progress"),
            DeploymentError::NothingDeployed(env) => write!(f, "{env} has nothing deployed"),
            DeploymentError::Unhealthy { env, version } => {
                write!(f, "{env} ({version}) failed its health check")
            }
            DeploymentError::NoRollbackTarget => f.write_str("nothing to roll back to"),
            DeploymentError::UnknownEnvironment(env) => write!(f, "unknown environment {env:?}"),
        }
    }
}

impl std::error::Error for DeploymentError {}

struct Deployment {
    version: String,
    handler: ServiceHandler,
}

/// Index 0 is blue, 1 is green; `live` and `rollback_target` are indices.
const NAMES: [&str; 2] = [BLUE, GREEN];

/// Two environments behind one router.
///
/// ```
/// use designpatterns::microservices::apigateway::{Request, Response};
/// use designpatterns::microservices::bluegreen::BlueGreenDeployment;
///
/// fn version(name: &'static str) -> impl FnMut(&Request) -> Response {
///     move |r: &Request| Response::new(200, if r.path == "/health" { "ok" } else { name })
/// }
/// let mut bg = BlueGreenDeployment::new("v1", version("v1"));
/// assert_eq!(bg.deploy("v2", version("v2")), Ok("green")); // users still on v1
/// assert_eq!(bg.switch_over(), Ok("green"));              // health check, then one flip
/// assert_eq!(bg.handle(&Request::new("GET", "/orders")).body, "v2");
/// assert_eq!(bg.rollback(), Ok("blue"));                  // instant: v1 never stopped
/// ```
pub struct BlueGreenDeployment {
    envs: [Option<Deployment>; 2],
    live: usize,
    rollback_target: Option<usize>,
    switching: bool,
    health_path: String,
}

impl fmt::Debug for BlueGreenDeployment {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("BlueGreenDeployment")
            .field("blue", &self.version_at(0))
            .field("green", &self.version_at(1))
            .field("live", &NAMES[self.live])
            .field("switching", &self.switching)
            .finish_non_exhaustive()
    }
}

impl BlueGreenDeployment {
    /// Starts with `initial_version` live on blue and green empty.
    pub fn new(
        initial_version: &str,
        initial_handler: impl FnMut(&Request) -> Response + 'static,
    ) -> Self {
        BlueGreenDeployment {
            envs: [
                Some(Deployment {
                    version: initial_version.to_string(),
                    handler: Box::new(initial_handler),
                }),
                None,
            ],
            live: 0,
            rollback_target: None,
            switching: false,
            health_path: DEFAULT_HEALTH_PATH.to_string(),
        }
    }

    /// Uses `path` instead of [`DEFAULT_HEALTH_PATH`] for health checks.
    pub fn with_health_path(mut self, path: &str) -> Self {
        self.health_path = path.to_string();
        self
    }

    fn version_at(&self, index: usize) -> &str {
        self.envs[index].as_ref().map_or("", |d| d.version.as_str())
    }

    /// The environment taking traffic.
    pub fn live(&self) -> &'static str {
        NAMES[self.live]
    }

    /// The other environment.
    pub fn idle(&self) -> &'static str {
        NAMES[1 - self.live]
    }

    /// The version deployed to `env`, `""` when it is empty.
    pub fn version_of(&self, env: &str) -> Result<&str, DeploymentError> {
        NAMES
            .iter()
            .position(|&n| n == env)
            .map(|i| self.version_at(i))
            .ok_or_else(|| DeploymentError::UnknownEnvironment(env.to_string()))
    }

    /// Whether a switch is between `begin_switch` and `complete_switch` / `abort_switch`.
    pub fn is_switching(&self) -> bool {
        self.switching
    }

    /// Installs `version` on the idle environment and returns its name.
    pub fn deploy(
        &mut self,
        version: &str,
        handler: impl FnMut(&Request) -> Response + 'static,
    ) -> Result<&'static str, DeploymentError> {
        if self.switching {
            return Err(DeploymentError::SwitchInProgress);
        }
        let target = 1 - self.live;
        self.envs[target] = Some(Deployment {
            version: version.to_string(),
            handler: Box::new(handler),
        });
        // The idle side *was* the rollback target; it now runs something untested.
        self.rollback_target = None;
        Ok(NAMES[target])
    }

    /// Health-checks the idle environment and reserves the switch; returns
    /// the target's name. On error nothing changes.
    pub fn begin_switch(&mut self) -> Result<&'static str, DeploymentError> {
        if self.switching {
            return Err(DeploymentError::SwitchInProgress);
        }
        let target = 1 - self.live;
        let health = Request::new("GET", &self.health_path);
        let deployment = self.envs[target]
            .as_mut()
            .ok_or(DeploymentError::NothingDeployed(NAMES[target]))?;
        if (deployment.handler)(&health).status != 200 {
            return Err(DeploymentError::Unhealthy {
                env: NAMES[target],
                version: deployment.version.clone(),
            });
        }
        // Only now, after a passed check, is the switch in progress.
        self.switching = true;
        Ok(NAMES[target])
    }

    /// Flips traffic to the reserved target and returns the new live name.
    pub fn complete_switch(&mut self) -> Result<&'static str, DeploymentError> {
        if !self.switching {
            return Err(DeploymentError::NoSwitch);
        }
        // One assignment is the atomic step: every later request sees the new side.
        self.rollback_target = Some(self.live);
        self.live = 1 - self.live;
        self.switching = false;
        Ok(NAMES[self.live])
    }

    /// Cancels a reserved switch; the live side never changed.
    pub fn abort_switch(&mut self) -> Result<(), DeploymentError> {
        if !self.switching {
            return Err(DeploymentError::NoSwitch);
        }
        self.switching = false;
        Ok(())
    }

    /// `begin_switch` then `complete_switch`.
    pub fn switch_over(&mut self) -> Result<&'static str, DeploymentError> {
        self.begin_switch()?;
        self.complete_switch()
    }

    /// Sends traffic back to the previous environment at once, without a
    /// health check (it was serving a moment ago), and returns the new live
    /// name. A second rollback rolls forward again.
    pub fn rollback(&mut self) -> Result<&'static str, DeploymentError> {
        if self.switching {
            return Err(DeploymentError::SwitchInProgress);
        }
        let target = self
            .rollback_target
            .ok_or(DeploymentError::NoRollbackTarget)?;
        self.rollback_target = Some(self.live);
        self.live = target;
        Ok(NAMES[self.live])
    }

    /// Serves `request` from the live environment (the old side while a
    /// switch is in progress).
    pub fn handle(&mut self, request: &Request) -> Response {
        let live = self.envs[self.live]
            .as_mut()
            .expect("the live side always has a deployment");
        (live.handler)(request)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn version(name: &'static str, health: u16) -> impl FnMut(&Request) -> Response {
        move |r: &Request| {
            if r.path == "/health" {
                Response::new(health, "health")
            } else {
                Response::new(200, name)
            }
        }
    }

    fn body(bg: &mut BlueGreenDeployment) -> String {
        bg.handle(&Request::new("GET", "/")).body
    }

    #[test]
    fn initial_state() {
        let mut bg = BlueGreenDeployment::new("v1", version("v1", 200));
        assert_eq!(
            (bg.live(), bg.idle(), bg.is_switching()),
            (BLUE, GREEN, false)
        );
        assert_eq!(
            (bg.version_of(BLUE), bg.version_of(GREEN)),
            (Ok("v1"), Ok(""))
        );
        assert_eq!(body(&mut bg), "v1");
    }

    #[test]
    fn deploy_is_invisible_until_the_switch() {
        let mut bg = BlueGreenDeployment::new("v1", version("v1", 200));
        assert_eq!(bg.deploy("v2", version("v2", 200)), Ok(GREEN));
        assert_eq!(body(&mut bg), "v1");
        assert_eq!(bg.switch_over(), Ok(GREEN));
        assert_eq!(body(&mut bg), "v2");
        assert_eq!(bg.deploy("v3", version("v3", 200)), Ok(BLUE));
    }

    #[test]
    fn rollback_is_instant_and_toggles() {
        let mut bg = BlueGreenDeployment::new("v1", version("v1", 200));
        bg.deploy("v2", version("v2", 200)).unwrap();
        bg.switch_over().unwrap();
        assert_eq!(bg.rollback(), Ok(BLUE));
        assert_eq!(body(&mut bg), "v1");
        assert_eq!(bg.rollback(), Ok(GREEN));
        assert_eq!(body(&mut bg), "v2");
    }

    #[test]
    fn empty_or_unhealthy_idle_is_refused() {
        let mut bg = BlueGreenDeployment::new("v1", version("v1", 200));
        assert_eq!(
            bg.switch_over(),
            Err(DeploymentError::NothingDeployed(GREEN))
        );
        bg.deploy("v2", version("v2", 503)).unwrap();
        assert_eq!(
            bg.begin_switch(),
            Err(DeploymentError::Unhealthy {
                env: GREEN,
                version: "v2".to_string()
            })
        );
        assert_eq!((bg.live(), bg.is_switching()), (BLUE, false));
    }

    #[test]
    fn custom_health_path() {
        let mut bg = BlueGreenDeployment::new("v1", version("v1", 200)).with_health_path("/ready");
        bg.deploy("v2", |r: &Request| {
            Response::new(if r.path == "/ready" { 200 } else { 404 }, "")
        })
        .unwrap();
        assert_eq!(bg.switch_over(), Ok(GREEN));
    }

    #[test]
    fn switch_in_progress_guards() {
        let mut bg = BlueGreenDeployment::new("v1", version("v1", 200));
        bg.deploy("v2", version("v2", 200)).unwrap();
        assert_eq!(bg.begin_switch(), Ok(GREEN));
        assert!(bg.is_switching());
        assert_eq!(body(&mut bg), "v1", "traffic stays on the old side");
        assert_eq!(
            bg.deploy("v3", version("v3", 200)),
            Err(DeploymentError::SwitchInProgress)
        );
        assert_eq!(bg.begin_switch(), Err(DeploymentError::SwitchInProgress));
        assert_eq!(bg.rollback(), Err(DeploymentError::SwitchInProgress));
        assert_eq!(bg.complete_switch(), Ok(GREEN));
        assert_eq!(bg.complete_switch(), Err(DeploymentError::NoSwitch));
    }

    #[test]
    fn abort_keeps_the_old_version_live() {
        let mut bg = BlueGreenDeployment::new("v1", version("v1", 200));
        assert_eq!(bg.abort_switch(), Err(DeploymentError::NoSwitch));
        bg.deploy("v2", version("v2", 200)).unwrap();
        bg.begin_switch().unwrap();
        assert_eq!(bg.abort_switch(), Ok(()));
        assert_eq!((bg.is_switching(), bg.live()), (false, BLUE));
        assert_eq!(body(&mut bg), "v1");
    }

    #[test]
    fn unknown_environment_and_nothing_to_roll_back_to() {
        let mut bg = BlueGreenDeployment::new("v1", version("v1", 200));
        assert_eq!(
            bg.version_of("purple"),
            Err(DeploymentError::UnknownEnvironment("purple".to_string()))
        );
        assert_eq!(bg.rollback(), Err(DeploymentError::NoRollbackTarget));
    }
}
