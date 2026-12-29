//! The sidecar's lifecycle, and the two ordering bugs every mesh has had.
//!
//! A sidecar is a second process in the pod, and the pod has no idea that
//! the app depends on it. Two orderings go wrong:
//!
//! 1. **The app starts before the sidecar is ready.** The app's first
//!    outbound calls (often a config fetch at startup) go to a proxy that
//!    has no routes yet. They fail, the app exits, and Kubernetes restarts
//!    it after a back-off: the pod takes 10 s or more to start instead of
//!    2. The fix is to start the app only when the sidecar reports ready
//!    (Istio's `holdApplicationUntilProxyStarts`, Kubernetes native sidecar
//!    containers with a startup probe, which start before the app).
//! 2. **The sidecar exits before the app has drained.** On pod deletion both
//!    get SIGTERM. If the proxy exits at once, the requests the app is still
//!    finishing cannot make their outbound calls or even send their answer.
//!    A fixed drain time (Istio's `terminationDrainDuration`, 5 s by default)
//!    covers short requests only. The fix is to keep the proxy up until the
//!    app has no requests left (Istio's `EXIT_ON_ZERO_ACTIVE_CONNECTIONS`,
//!    or native sidecars, which Kubernetes stops after the app).
//!
//! [`Lifecycle`] is the state machine the real proxy uses;
//! [`simulate_startup`] and [`simulate_shutdown`] replay both orderings on a
//! virtual clock (the `lifecycle.json` worked example).
//!
//! Author: Animesh Kumar Dubey

/// Where the sidecar is in its life.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Phase {
    /// Running, no config yet: not ready, outbound calls fail with `NC`.
    Starting,
    /// Config applied: ready.
    Ready,
    /// SIGTERM received: not ready; inbound accepted for a grace period,
    /// outbound until it exits.
    Draining,
    /// Gone.
    Stopped,
}

impl Phase {
    /// A label for logs and JSON.
    pub fn as_str(self) -> &'static str {
        match self {
            Phase::Starting => "starting",
            Phase::Ready => "ready",
            Phase::Draining => "draining",
            Phase::Stopped => "stopped",
        }
    }
}

/// When a draining sidecar exits.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ExitPolicy {
    /// At once (the bug).
    Immediately,
    /// After a fixed time (a common half fix).
    After(u64),
    /// When the grace period for new inbound requests is over and the app
    /// has no request in flight, or after `max_ms`.
    WhenAppDone {
        /// Upper bound on the drain.
        max_ms: u64,
    },
}

/// The lifecycle state machine.
#[derive(Debug, Clone)]
pub struct Lifecycle {
    phase: Phase,
    drain_started_ms: u64,
    /// How long inbound requests are still accepted after SIGTERM (time for
    /// callers to learn that this endpoint is going away).
    pub inbound_grace_ms: u64,
    /// When to exit.
    pub exit: ExitPolicy,
}

impl Lifecycle {
    /// A starting sidecar.
    pub fn new(inbound_grace_ms: u64, exit: ExitPolicy) -> Self {
        Lifecycle {
            phase: Phase::Starting,
            drain_started_ms: 0,
            inbound_grace_ms,
            exit,
        }
    }

    /// The phase.
    pub fn phase(&self) -> Phase {
        self.phase
    }

    /// The first config was applied.
    pub fn on_config_applied(&mut self) {
        if self.phase == Phase::Starting {
            self.phase = Phase::Ready;
        }
    }

    /// SIGTERM (or `POST /admin/drain`).
    pub fn begin_drain(&mut self, now_ms: u64) {
        if matches!(self.phase, Phase::Starting | Phase::Ready) {
            self.phase = Phase::Draining;
            self.drain_started_ms = now_ms;
        }
    }

    /// `/ready`: only when ready (a draining pod must leave the endpoints).
    pub fn is_ready(&self) -> bool {
        self.phase == Phase::Ready
    }

    /// May a new inbound request be accepted?
    pub fn accepts_inbound(&self, now_ms: u64) -> bool {
        match self.phase {
            Phase::Ready => true,
            Phase::Draining => now_ms < self.drain_started_ms + self.inbound_grace_ms,
            _ => false,
        }
    }

    /// May the app's outbound calls be proxied? (Starting has no routes, so
    /// they fail with `NC` anyway.)
    pub fn accepts_outbound(&self) -> bool {
        matches!(self.phase, Phase::Ready | Phase::Draining)
    }

    /// May a draining sidecar exit now, with `app_active` requests in the app?
    pub fn may_exit(&self, now_ms: u64, app_active: u64) -> bool {
        if self.phase != Phase::Draining {
            return self.phase == Phase::Stopped;
        }
        let waited = now_ms.saturating_sub(self.drain_started_ms);
        match self.exit {
            ExitPolicy::Immediately => true,
            ExitPolicy::After(ms) => waited >= ms,
            // An idle app is not done while callers may still send to it.
            ExitPolicy::WhenAppDone { max_ms } => {
                (app_active == 0 && waited >= self.inbound_grace_ms) || waited >= max_ms
            }
        }
    }

    /// The process is gone.
    pub fn stop(&mut self) {
        self.phase = Phase::Stopped;
    }
}

/// How the pod orders its containers at startup.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StartOrder {
    /// Both start at once (plain containers).
    Concurrent,
    /// The app starts once the sidecar is ready.
    HoldAppUntilReady,
}

/// The result of [`simulate_startup`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StartupReport {
    /// The ordering.
    pub order: &'static str,
    /// Outbound calls that failed with `NC`.
    pub failed_calls: u32,
    /// App restarts (crash loop).
    pub app_restarts: u32,
    /// When the pod could serve (its startup fetch succeeded).
    pub serving_at_ms: u64,
    /// (time, event).
    pub events: Vec<(u64, String)>,
}

/// One pod starting at 0 ms. The sidecar gets its first config at
/// `sidecar_ready_ms` (1,500). The app boots in 400 ms, then fetches its
/// settings through the sidecar: 3 tries 200 ms apart, and it exits if all
/// fail; Kubernetes restarts it after 10 s (CrashLoopBackOff's first delay).
pub fn simulate_startup(order: StartOrder, sidecar_ready_ms: u64) -> StartupReport {
    const BOOT: u64 = 400;
    const TRIES: u32 = 3;
    const GAP: u64 = 200;
    const BACKOFF: u64 = 10_000;
    let mut lc = Lifecycle::new(0, ExitPolicy::Immediately);
    let mut events = vec![(0, "pod scheduled; sidecar starts".to_string())];
    let mut app_start = match order {
        StartOrder::Concurrent => 0,
        StartOrder::HoldAppUntilReady => sidecar_ready_ms,
    };
    let (mut failed, mut restarts) = (0, 0);
    let mut ready_logged = false;
    loop {
        events.push((app_start, "app container starts".into()));
        let mut t = app_start + BOOT;
        for _ in 0..TRIES {
            if !ready_logged && t >= sidecar_ready_ms {
                events.push((
                    sidecar_ready_ms,
                    "sidecar ready (first config ACKed)".into(),
                ));
                ready_logged = true;
            }
            if t >= sidecar_ready_ms {
                lc.on_config_applied();
            }
            if lc.accepts_outbound() {
                events.push((t, "app fetch of its settings: 200, serving".into()));
                if !ready_logged {
                    events.push((
                        sidecar_ready_ms,
                        "sidecar ready (first config ACKed)".into(),
                    ));
                }
                events.sort_by_key(|e| e.0);
                return StartupReport {
                    order: match order {
                        StartOrder::Concurrent => "concurrent",
                        StartOrder::HoldAppUntilReady => "hold app until sidecar ready",
                    },
                    failed_calls: failed,
                    app_restarts: restarts,
                    serving_at_ms: t,
                    events,
                };
            }
            failed += 1;
            events.push((t, "app fetch: 503 NC (sidecar has no config)".into()));
            t += GAP;
        }
        t -= GAP;
        restarts += 1;
        events.push((t, "app exits: cannot load settings".into()));
        app_start = t + BACKOFF;
    }
}

/// The result of [`simulate_shutdown`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShutdownReport {
    /// The sidecar's exit policy.
    pub policy: String,
    /// Requests that were in the app and failed (their outbound call or
    /// their answer had no proxy left).
    pub failed: u32,
    /// Requests that arrived after the sidecar closed and were refused at
    /// connect: safe for the caller to retry on another endpoint.
    pub refused_at_connect: u32,
    /// Requests that completed.
    pub completed: u32,
    /// When the app exited.
    pub app_exit_ms: u64,
    /// When the sidecar exited.
    pub sidecar_exit_ms: u64,
}

/// Delete a pod at 0 ms (SIGTERM to both containers). Callers keep sending a
/// request every 50 ms until the endpoint removal reaches them at 1,000 ms.
/// A request spends 300 ms in the app and makes one outbound call 250 ms in;
/// one long request (a report) arrived at -500 ms and runs 7,000 ms, with
/// its outbound call at 6,900 ms. The app keeps accepting for 2,000 ms
/// (its own pre-stop delay), then finishes what it has and exits. The
/// sidecar accepts inbound for the same 2,000 ms if it is still up.
pub fn simulate_shutdown(exit: ExitPolicy) -> ShutdownReport {
    const GRACE: u64 = 2_000;
    // (arrival, duration, outbound offset), times relative to SIGTERM (+10 s
    // so that they stay unsigned: SIGTERM is at 10,000).
    const T0: u64 = 10_000;
    let mut reqs: Vec<(u64, u64, u64)> = (0..40).map(|i| (T0 - 1_000 + 50 * i, 300, 250)).collect();
    reqs.push((T0 - 500, 7_000, 6_900));
    reqs.sort();
    let mut lc = Lifecycle::new(GRACE, exit);
    lc.on_config_applied();
    lc.begin_drain(T0);
    // The app exits when the last request it accepted is done.
    let accepted_by_app = |a: u64| a < T0 + GRACE;
    let app_exit = reqs
        .iter()
        .filter(|r| accepted_by_app(r.0))
        .map(|r| r.0 + r.1)
        .max()
        .unwrap_or(T0)
        .max(T0 + GRACE);
    // Step the clock in 10 ms ticks until the sidecar may exit.
    let mut t = T0;
    loop {
        let active = reqs
            .iter()
            .filter(|r| accepted_by_app(r.0) && r.0 <= t && t < r.0 + r.1)
            .count() as u64;
        if lc.may_exit(t, active) {
            break;
        }
        t += 10;
    }
    let sidecar_exit = t;
    lc.stop();
    let (mut failed, mut refused, mut completed) = (0, 0, 0);
    for &(a, d, out) in &reqs {
        let sidecar_up_at_arrival = a < T0 || (a < sidecar_exit && a < T0 + GRACE);
        if !sidecar_up_at_arrival {
            refused += 1;
        } else if a + out < sidecar_exit && a + d <= sidecar_exit {
            completed += 1;
        } else {
            failed += 1;
        }
    }
    ShutdownReport {
        policy: match exit {
            ExitPolicy::Immediately => "exit immediately".into(),
            ExitPolicy::After(ms) => format!("fixed drain {} s", ms / 1_000),
            ExitPolicy::WhenAppDone { max_ms } => {
                format!("drain until the app is done (max {} s)", max_ms / 1_000)
            }
        },
        failed,
        refused_at_connect: refused,
        completed,
        app_exit_ms: app_exit - T0,
        sidecar_exit_ms: sidecar_exit - T0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_state_machine() {
        let mut lc = Lifecycle::new(1_000, ExitPolicy::WhenAppDone { max_ms: 30_000 });
        assert_eq!(lc.phase(), Phase::Starting);
        assert!(!lc.is_ready() && !lc.accepts_inbound(0) && !lc.accepts_outbound());
        lc.on_config_applied();
        assert!(lc.is_ready() && lc.accepts_inbound(0) && lc.accepts_outbound());
        lc.begin_drain(100);
        assert_eq!(lc.phase().as_str(), "draining");
        assert!(!lc.is_ready(), "a draining pod reports not ready");
        assert!(lc.accepts_inbound(1_099) && !lc.accepts_inbound(1_100));
        assert!(lc.accepts_outbound());
        assert!(!lc.may_exit(5_000, 2));
        assert!(
            !lc.may_exit(1_099, 0) && lc.may_exit(1_100, 0),
            "an idle sidecar still waits out the inbound grace period"
        );
        assert!(lc.may_exit(5_000, 0));
        assert!(lc.may_exit(30_100, 2), "bounded by max_ms");
        lc.on_config_applied();
        assert_eq!(
            lc.phase(),
            Phase::Draining,
            "a config push does not undrain"
        );
        lc.stop();
        assert!(!lc.accepts_outbound() && lc.may_exit(0, 9));
        let fixed = {
            let mut l = Lifecycle::new(0, ExitPolicy::After(5_000));
            l.begin_drain(0);
            l
        };
        assert!(!fixed.may_exit(4_999, 0) && fixed.may_exit(5_000, 3));
    }

    #[test]
    fn starting_the_app_first_costs_a_crash_loop() {
        let bad = simulate_startup(StartOrder::Concurrent, 1_500);
        assert_eq!(
            (bad.failed_calls, bad.app_restarts, bad.serving_at_ms),
            (3, 1, 11_200)
        );
        let good = simulate_startup(StartOrder::HoldAppUntilReady, 1_500);
        assert_eq!(
            (good.failed_calls, good.app_restarts, good.serving_at_ms),
            (0, 0, 1_900)
        );
        assert!(good.events.windows(2).all(|w| w[0].0 <= w[1].0));
    }

    #[test]
    fn only_draining_until_the_app_is_done_fails_nothing() {
        let now = simulate_shutdown(ExitPolicy::Immediately);
        assert_eq!(
            (now.failed, now.refused_at_connect, now.sidecar_exit_ms),
            (6, 20, 0)
        );
        let fixed = simulate_shutdown(ExitPolicy::After(5_000));
        assert_eq!(
            (
                fixed.failed,
                fixed.refused_at_connect,
                fixed.sidecar_exit_ms
            ),
            (1, 0, 5_000)
        );
        let done = simulate_shutdown(ExitPolicy::WhenAppDone { max_ms: 30_000 });
        assert_eq!((done.failed, done.refused_at_connect), (0, 0));
        assert_eq!((done.app_exit_ms, done.sidecar_exit_ms), (6_500, 6_500));
        assert_eq!(done.completed, 41);
    }
}
