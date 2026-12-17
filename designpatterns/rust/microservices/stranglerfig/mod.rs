//! # Strangler Fig
//!
//! Replace a legacy system one route at a time, with a router in front of
//! both. Each routed path prefix of a [`StranglerRouter`] has a mode:
//!
//! * none: the legacy system answers (the default for everything);
//! * [`RouteMode::Migrated`]: the modern service answers;
//! * [`RouteMode::Shadow`]: legacy answers, but `GET`s are also sent to the
//!   modern service and differences are logged, so new code meets real
//!   traffic before anyone depends on it.
//!
//! Prefixes match on path-segment boundaries and the longest one wins,
//! exactly like the API gateway's route table. [`StranglerRouter::rollback`]
//! removes a prefix: legacy is back at once. Behaviour matches
//! `designpatterns/fixtures/regression/stranglerfig.json`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

use crate::microservices::apigateway::{Request, Response, ServiceHandler};

/// Name returned by [`StranglerRouter::route`] for the legacy system.
pub const LEGACY: &str = "legacy";
/// Name returned by [`StranglerRouter::route`] for the modern service.
pub const MODERN: &str = "modern";

/// How a routed prefix is served.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RouteMode {
    /// Legacy answers; GETs are compared with the modern service.
    Shadow,
    /// The modern service answers.
    Migrated,
}

impl RouteMode {
    /// `"shadow"` or `"migrated"` (the fixture spelling).
    pub fn as_str(self) -> &'static str {
        match self {
            RouteMode::Shadow => "shadow",
            RouteMode::Migrated => "migrated",
        }
    }
}

impl fmt::Display for RouteMode {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// An invalid prefix or a migration step that does not fit the current state.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StranglerError {
    /// The prefix does not start with `/` or ends with `/` (other than `/`).
    InvalidPrefix(String),
    /// `shadow` of a routed prefix, or `migrate` of a migrated one.
    AlreadyRouted(String, RouteMode),
    /// `rollback` of a prefix that is not routed.
    NotRouted(String),
}

impl fmt::Display for StranglerError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            StranglerError::InvalidPrefix(p) => {
                write!(f, "prefix must start with / and not end with /: {p:?}")
            }
            StranglerError::AlreadyRouted(p, mode) => write!(f, "{p} is already {mode}"),
            StranglerError::NotRouted(p) => write!(f, "{p} is not migrated or shadowed"),
        }
    }
}

impl std::error::Error for StranglerError {}

/// Routes each request to the legacy system or the modern service.
///
/// ```
/// use designpatterns::microservices::apigateway::{Request, Response};
/// use designpatterns::microservices::stranglerfig::StranglerRouter;
///
/// let mut router = StranglerRouter::new(
///     |r: &Request| Response::new(200, &format!("ok:{}", r.path)),    // legacy
///     |r: &Request| Response::new(200, &format!("ok:{}:v2", r.path)), // modern
/// );
/// router.shadow("/orders").unwrap();
/// router.handle(&Request::new("GET", "/orders/1")); // legacy answers, modern is compared
/// assert_eq!(router.mismatches(), ["GET /orders/1 legacy=200:ok:/orders/1 modern=200:ok:/orders/1:v2"]);
/// router.migrate("/orders").unwrap();
/// assert_eq!(router.route("/orders/1"), "modern");
/// router.rollback("/orders").unwrap();              // one call puts legacy back
/// assert_eq!(router.route("/orders/1"), "legacy");
/// ```
pub struct StranglerRouter {
    legacy: ServiceHandler,
    modern: ServiceHandler,
    // BTreeMap keeps routes() sorted by prefix for free.
    modes: BTreeMap<String, RouteMode>,
    mismatches: Vec<String>,
}

impl fmt::Debug for StranglerRouter {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("StranglerRouter")
            .field("modes", &self.modes)
            .field("mismatches", &self.mismatches)
            .finish_non_exhaustive()
    }
}

fn check(prefix: &str) -> Result<(), StranglerError> {
    if !prefix.starts_with('/') || (prefix != "/" && prefix.ends_with('/')) {
        return Err(StranglerError::InvalidPrefix(prefix.to_string()));
    }
    Ok(())
}

/// Whole-segment match: `/orders` covers `/orders/1` but not `/ordersx`.
fn matches(prefix: &str, path: &str) -> bool {
    prefix == "/"
        || path == prefix
        || (path.starts_with(prefix) && path.as_bytes().get(prefix.len()) == Some(&b'/'))
}

impl StranglerRouter {
    /// A router that sends everything to `legacy`.
    pub fn new(
        legacy: impl FnMut(&Request) -> Response + 'static,
        modern: impl FnMut(&Request) -> Response + 'static,
    ) -> Self {
        StranglerRouter {
            legacy: Box::new(legacy),
            modern: Box::new(modern),
            modes: BTreeMap::new(),
            mismatches: Vec::new(),
        }
    }

    /// Starts shadowing a prefix that is not routed yet.
    pub fn shadow(&mut self, prefix: &str) -> Result<(), StranglerError> {
        check(prefix)?;
        if let Some(&mode) = self.modes.get(prefix) {
            return Err(StranglerError::AlreadyRouted(prefix.to_string(), mode));
        }
        self.modes.insert(prefix.to_string(), RouteMode::Shadow);
        Ok(())
    }

    /// Sends a prefix to the modern service (from nothing or from shadow).
    pub fn migrate(&mut self, prefix: &str) -> Result<(), StranglerError> {
        check(prefix)?;
        if self.modes.get(prefix) == Some(&RouteMode::Migrated) {
            return Err(StranglerError::AlreadyRouted(
                prefix.to_string(),
                RouteMode::Migrated,
            ));
        }
        self.modes.insert(prefix.to_string(), RouteMode::Migrated);
        Ok(())
    }

    /// Forgets a prefix so that legacy (or a shorter prefix) serves it again.
    pub fn rollback(&mut self, prefix: &str) -> Result<(), StranglerError> {
        self.modes
            .remove(prefix)
            .map(|_| ())
            .ok_or_else(|| StranglerError::NotRouted(prefix.to_string()))
    }

    /// The mode of the longest matching prefix.
    fn mode_for(&self, path: &str) -> Option<RouteMode> {
        self.modes
            .iter()
            .filter(|(prefix, _)| matches(prefix, path))
            .max_by_key(|(prefix, _)| prefix.len())
            .map(|(_, &mode)| mode)
    }

    /// Who answers `path`: [`MODERN`] or [`LEGACY`] (shadowed paths are
    /// answered by legacy).
    pub fn route(&self, path: &str) -> &'static str {
        if self.mode_for(path) == Some(RouteMode::Migrated) {
            MODERN
        } else {
            LEGACY
        }
    }

    /// Serves `request`; in shadow mode a GET is also compared with the
    /// modern answer. The caller always gets legacy's answer unless migrated.
    pub fn handle(&mut self, request: &Request) -> Response {
        let mode = self.mode_for(&request.path);
        if mode == Some(RouteMode::Migrated) {
            return (self.modern)(request);
        }
        let response = (self.legacy)(request);
        // Shadowing a write would perform it twice (two orders, two charges).
        if mode == Some(RouteMode::Shadow) && request.method == "GET" {
            let shadow = (self.modern)(request);
            if shadow.status != response.status || shadow.body != response.body {
                self.mismatches.push(format!(
                    "{} {} legacy={}:{} modern={}:{}",
                    request.method,
                    request.path,
                    response.status,
                    response.body,
                    shadow.status,
                    shadow.body
                ));
            }
        }
        response
    }

    /// Shadow differences, oldest first.
    pub fn mismatches(&self) -> &[String] {
        &self.mismatches
    }

    /// `"<prefix>=<mode>"` for every routed prefix, sorted by prefix.
    pub fn routes(&self) -> Vec<String> {
        self.modes
            .iter()
            .map(|(prefix, mode)| format!("{prefix}={mode}"))
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;
    use std::rc::Rc;

    fn router() -> (StranglerRouter, Rc<Cell<u32>>) {
        let modern_calls = Rc::new(Cell::new(0));
        let calls = Rc::clone(&modern_calls);
        let r = StranglerRouter::new(
            |r: &Request| Response::new(200, &format!("legacy {}", r.path)),
            move |r: &Request| {
                calls.set(calls.get() + 1);
                Response::new(200, &format!("modern {}", r.path))
            },
        );
        (r, modern_calls)
    }

    #[test]
    fn everything_is_legacy_at_first() {
        let (mut r, calls) = router();
        assert_eq!(r.route("/orders/1"), LEGACY);
        assert_eq!(
            r.handle(&Request::new("GET", "/orders/1")).body,
            "legacy /orders/1"
        );
        assert_eq!(calls.get(), 0);
        assert!(r.routes().is_empty());
    }

    #[test]
    fn migrate_sends_the_prefix_and_its_subpaths_to_modern() {
        let (mut r, _) = router();
        r.migrate("/orders").unwrap();
        assert_eq!(r.route("/orders"), MODERN);
        assert_eq!(r.route("/orders/1/items"), MODERN);
        assert_eq!(r.route("/ordersx"), LEGACY);
        assert_eq!(
            r.handle(&Request::new("POST", "/orders")).body,
            "modern /orders"
        );
        assert_eq!(r.routes(), ["/orders=migrated"]);
    }

    #[test]
    fn rollback_falls_back_to_the_next_shorter_prefix() {
        let (mut r, _) = router();
        r.migrate("/orders").unwrap();
        r.shadow("/orders/export").unwrap();
        assert_eq!(r.route("/orders/export/1"), LEGACY);
        r.rollback("/orders/export").unwrap();
        assert_eq!(r.route("/orders/export/1"), MODERN);
        r.rollback("/orders").unwrap();
        assert_eq!(r.route("/orders/export/1"), LEGACY);
    }

    #[test]
    fn invalid_prefixes_are_rejected() {
        let (mut r, _) = router();
        for p in ["", "orders", "/orders/", "//"] {
            assert_eq!(
                r.migrate(p),
                Err(StranglerError::InvalidPrefix(p.to_string()))
            );
            assert!(r.shadow(p).is_err());
        }
    }

    #[test]
    fn state_errors() {
        let (mut r, _) = router();
        r.migrate("/a").unwrap();
        assert!(matches!(
            r.migrate("/a"),
            Err(StranglerError::AlreadyRouted(..))
        ));
        assert!(matches!(
            r.shadow("/a"),
            Err(StranglerError::AlreadyRouted(..))
        ));
        assert_eq!(
            r.rollback("/b"),
            Err(StranglerError::NotRouted("/b".to_string()))
        );
        r.shadow("/b").unwrap();
        r.migrate("/b").unwrap(); // shadow -> migrated is the normal path
        assert_eq!(r.routes(), ["/a=migrated", "/b=migrated"]);
    }

    #[test]
    fn shadow_answers_from_legacy_and_logs_differences() {
        let (mut r, calls) = router();
        r.shadow("/search").unwrap();
        assert_eq!(
            r.handle(&Request::new("GET", "/search/shoes")).body,
            "legacy /search/shoes"
        );
        assert_eq!(calls.get(), 1);
        assert_eq!(
            r.mismatches(),
            ["GET /search/shoes legacy=200:legacy /search/shoes modern=200:modern /search/shoes"]
        );
    }

    #[test]
    fn identical_shadow_answers_are_not_logged() {
        let mut r = StranglerRouter::new(
            |r: &Request| Response::new(200, &r.path),
            |r: &Request| Response::new(200, &r.path),
        );
        r.shadow("/search").unwrap();
        r.handle(&Request::new("GET", "/search"));
        assert!(r.mismatches().is_empty());
    }

    #[test]
    fn root_prefix_completes_the_migration() {
        let (mut r, _) = router();
        r.migrate("/").unwrap();
        assert_eq!(r.route("/anything/at/all"), MODERN);
    }
}
