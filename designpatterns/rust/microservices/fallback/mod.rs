//! # Fallback (graceful degradation)
//!
//! When a dependency fails, answer with something worse but useful instead
//! of an error. A recommendations service tries, in order:
//!
//! ```text
//! primary (the engine)  --fails-->  last known good value for this key (cache)
//!                       --miss--->  static default (bestsellers)
//!                       --fails-->  FallbackError (every step's failure listed)
//! ```
//!
//! Every success of the primary refreshes the cache for that key. Failures
//! never touch the cache, and the default is **not** cached: caching it would
//! hide the user's real last good value on later failures. Every answer
//! carries its [`FallbackSource`], so callers and dashboards can see when the
//! service is degraded. Behaviour matches
//! `designpatterns/fixtures/regression/fallback.json`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::HashMap;
use std::fmt;

/// Which step of the chain produced a value.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FallbackSource {
    /// The real dependency answered.
    Primary,
    /// The last known good value for this key.
    Cache,
    /// The static default.
    Default,
}

impl FallbackSource {
    /// Lower-case name used in the fixtures, e.g. `"cache"`.
    pub fn as_str(self) -> &'static str {
        match self {
            FallbackSource::Primary => "primary",
            FallbackSource::Cache => "cache",
            FallbackSource::Default => "default",
        }
    }
}

impl fmt::Display for FallbackSource {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// A value and the step that produced it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FallbackResult<V> {
    /// The answer.
    pub value: V,
    /// Where it came from.
    pub source: FallbackSource,
}

/// No step of the chain could answer. Lists each step's failure in order.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FallbackError {
    /// The key that was asked for.
    pub key: String,
    /// `(step, reason)` for every step tried, in chain order.
    pub failures: Vec<(FallbackSource, String)>,
}

impl fmt::Display for FallbackError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "no fallback left for {:?}", self.key)?;
        for (source, reason) in &self.failures {
            write!(f, "; {source}: {reason}")?;
        }
        Ok(())
    }
}

impl std::error::Error for FallbackError {}

type Primary<'a, V> = Box<dyn FnMut(&str) -> Result<V, String> + 'a>;
type Supplier<'a, V> = Box<dyn FnMut() -> Result<V, String> + 'a>;

/// primary → last known good (per key) → static default.
///
/// ```
/// use std::cell::Cell;
/// use designpatterns::microservices::fallback::*;
/// let healthy = Cell::new(true);
/// let mut chain = FallbackChain::new(|user: &str| {
///     if healthy.get() { Ok(format!("recs-{user}")) } else { Err("engine down") }
/// })
/// .with_default(|| Ok::<_, &str>("bestsellers".to_string()));
/// assert_eq!(chain.get("u1")?.source, FallbackSource::Primary);
/// healthy.set(false);
/// let cached = chain.get("u1")?;
/// assert_eq!((cached.value.as_str(), cached.source), ("recs-u1", FallbackSource::Cache));
/// assert_eq!(chain.get("u2")?.source, FallbackSource::Default);
/// # Ok::<(), FallbackError>(())
/// ```
pub struct FallbackChain<'a, V: Clone> {
    primary: Primary<'a, V>,
    default_supplier: Option<Supplier<'a, V>>,
    cache: HashMap<String, V>,
}

impl<'a, V: Clone> FallbackChain<'a, V> {
    /// A chain with `primary` and no default. Any error type that can be
    /// displayed is accepted; it is kept as text in [`FallbackError`].
    pub fn new<E: fmt::Display>(mut primary: impl FnMut(&str) -> Result<V, E> + 'a) -> Self {
        FallbackChain {
            primary: Box::new(move |key| primary(key).map_err(|e| e.to_string())),
            default_supplier: None,
            cache: HashMap::new(),
        }
    }

    /// Adds the static default supplier (it may fail too).
    pub fn with_default<E: fmt::Display>(
        mut self,
        mut supplier: impl FnMut() -> Result<V, E> + 'a,
    ) -> Self {
        self.default_supplier = Some(Box::new(move || supplier().map_err(|e| e.to_string())));
        self
    }

    /// The last known good value for `key`, if any.
    pub fn cached(&self, key: &str) -> Option<&V> {
        self.cache.get(key)
    }

    /// The best value available for `key`.
    ///
    /// # Errors
    /// [`FallbackError`] when the primary failed, the cache had nothing for
    /// `key` and there is no default or it failed too.
    pub fn get(&mut self, key: &str) -> Result<FallbackResult<V>, FallbackError> {
        let mut failures = Vec::new();
        match (self.primary)(key) {
            Ok(value) => {
                self.cache.insert(key.to_string(), value.clone());
                return Ok(FallbackResult {
                    value,
                    source: FallbackSource::Primary,
                });
            }
            Err(e) => failures.push((FallbackSource::Primary, e)),
        }
        if let Some(value) = self.cache.get(key) {
            return Ok(FallbackResult {
                value: value.clone(),
                source: FallbackSource::Cache,
            });
        }
        failures.push((FallbackSource::Cache, "no cached value".to_string()));
        match self.default_supplier.as_mut() {
            None => failures.push((FallbackSource::Default, "no default configured".into())),
            // Deliberately not cached: see the module docs.
            Some(supplier) => match supplier() {
                Ok(value) => {
                    return Ok(FallbackResult {
                        value,
                        source: FallbackSource::Default,
                    })
                }
                Err(e) => failures.push((FallbackSource::Default, e)),
            },
        }
        Err(FallbackError {
            key: key.to_string(),
            failures,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    #[test]
    fn primary_success_is_returned_and_cached() {
        let mut chain = FallbackChain::new(|u: &str| Ok::<_, &str>(format!("recs-{u}")));
        let r = chain.get("u1").unwrap();
        assert_eq!(
            (r.value.as_str(), r.source),
            ("recs-u1", FallbackSource::Primary)
        );
        assert_eq!(chain.cached("u1"), Some(&"recs-u1".to_string()));
        assert_eq!(chain.cached("u2"), None);
    }

    #[test]
    fn failure_serves_cache_then_default() {
        let healthy = Cell::new(true);
        let mut chain = FallbackChain::new(|u: &str| {
            if healthy.get() {
                Ok(format!("recs-{u}"))
            } else {
                Err("engine down")
            }
        })
        .with_default(|| Ok::<_, &str>("bestsellers".to_string()));
        chain.get("u1").unwrap();
        healthy.set(false);
        assert_eq!(chain.get("u1").unwrap().source, FallbackSource::Cache);
        let d = chain.get("u2").unwrap();
        assert_eq!(
            (d.value.as_str(), d.source),
            ("bestsellers", FallbackSource::Default)
        );
        assert_eq!(chain.cached("u2"), None, "the default must not be cached");
    }

    #[test]
    fn success_replaces_the_cached_value() {
        let version = Cell::new(1);
        let mut chain = FallbackChain::new(|u: &str| {
            let v = version.get();
            if v == 0 {
                Err("down".to_string())
            } else {
                Ok(format!("{u}-v{v}"))
            }
        });
        chain.get("u1").unwrap();
        version.set(2);
        chain.get("u1").unwrap();
        version.set(0);
        assert_eq!(chain.get("u1").unwrap().value, "u1-v2");
    }

    #[test]
    fn nothing_left_lists_every_failure() {
        let mut chain = FallbackChain::new(|_: &str| Err::<String, _>("engine down"));
        let err = chain.get("u1").unwrap_err();
        assert_eq!(err.key, "u1");
        let steps: Vec<_> = err.failures.iter().map(|(s, _)| *s).collect();
        assert_eq!(
            steps,
            vec![
                FallbackSource::Primary,
                FallbackSource::Cache,
                FallbackSource::Default
            ]
        );
        assert!(err.to_string().contains("engine down"));
    }

    #[test]
    fn failing_default_moves_on_to_the_error() {
        let mut chain = FallbackChain::new(|_: &str| Err::<String, _>("down"))
            .with_default(|| Err::<String, _>("defaults store down"));
        let err = chain.get("u1").unwrap_err();
        assert_eq!(
            err.failures.last(),
            Some(&(FallbackSource::Default, "defaults store down".to_string()))
        );
    }
}
