//! # Proxy
//!
//! A proxy has the **same interface** as the object it stands in front of and
//! adds a concern on the way through. Two proxies over a slow
//! [`DataService`]:
//!
//! * [`CachingProxy`] remembers successful answers, so repeated reads do not
//!   hit the slow backend. It counts hits and misses, and the backend counts
//!   its own calls, so tests can *prove* a cache hit.
//! * [`AccessControlProxy`] refuses callers that are not on an allow list.
//!
//! Because both implement [`DataService`], they stack:
//! `AccessControlProxy<CachingProxy<SlowDataService>>`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, BTreeSet};
use std::fmt;

/// Errors a data service can return.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DataError {
    /// No record under this key.
    NotFound(String),
    /// The caller is not allowed to read.
    AccessDenied(String),
}

impl fmt::Display for DataError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            DataError::NotFound(k) => write!(f, "no record for key {k}"),
            DataError::AccessDenied(who) => write!(f, "access denied for {who}"),
        }
    }
}

impl std::error::Error for DataError {}

/// The shared interface of the real service and its proxies.
pub trait DataService {
    /// Looks up `key`. Takes `&mut self` because proxies update caches and
    /// counters; a `RefCell` would hide that mutation from the caller.
    fn fetch(&mut self, key: &str) -> Result<String, DataError>;
}

/// The "real subject": an expensive backend (think database or remote API).
/// It does no actual sleeping; [`SlowDataService::call_count`] stands in for cost.
#[derive(Debug, Clone, Default)]
pub struct SlowDataService {
    records: BTreeMap<String, String>,
    calls: usize,
}

impl SlowDataService {
    /// A backend with the given records.
    pub fn new(records: &[(&str, &str)]) -> Self {
        SlowDataService {
            records: records
                .iter()
                .map(|(k, v)| (k.to_string(), v.to_string()))
                .collect(),
            calls: 0,
        }
    }

    /// How many times `fetch` reached this backend.
    pub fn call_count(&self) -> usize {
        self.calls
    }

    /// Changes a record (used to show why caches need invalidation).
    pub fn update(&mut self, key: &str, value: &str) {
        self.records.insert(key.to_string(), value.to_string());
    }
}

impl DataService for SlowDataService {
    fn fetch(&mut self, key: &str) -> Result<String, DataError> {
        self.calls += 1;
        self.records
            .get(key)
            .cloned()
            .ok_or_else(|| DataError::NotFound(key.to_string()))
    }
}

/// Caches successful lookups of any inner [`DataService`].
///
/// Errors are **not** cached: a missing record may be created later, and
/// caching the miss would hide it until the cache is cleared.
///
/// ```
/// use designpatterns::structural::proxy::*;
/// let mut proxy = CachingProxy::new(SlowDataService::new(&[("user:1", "Ann")]));
/// assert_eq!(proxy.fetch("user:1").unwrap(), "Ann");
/// assert_eq!(proxy.fetch("user:1").unwrap(), "Ann");
/// assert_eq!(proxy.inner().call_count(), 1); // second read was a cache hit
/// ```
#[derive(Debug, Clone)]
pub struct CachingProxy<S: DataService> {
    inner: S,
    cache: BTreeMap<String, String>,
    hits: usize,
    misses: usize,
}

impl<S: DataService> CachingProxy<S> {
    /// Wraps `inner` with an empty cache.
    pub fn new(inner: S) -> Self {
        CachingProxy {
            inner,
            cache: BTreeMap::new(),
            hits: 0,
            misses: 0,
        }
    }

    /// Reads answered from the cache.
    pub fn hits(&self) -> usize {
        self.hits
    }

    /// Reads that had to go to the inner service.
    pub fn misses(&self) -> usize {
        self.misses
    }

    /// Forgets one key so the next read refetches it.
    pub fn invalidate(&mut self, key: &str) {
        self.cache.remove(key);
    }

    /// The wrapped service.
    pub fn inner(&self) -> &S {
        &self.inner
    }

    /// The wrapped service, mutably (e.g. to change data behind the cache).
    pub fn inner_mut(&mut self) -> &mut S {
        &mut self.inner
    }
}

impl<S: DataService> DataService for CachingProxy<S> {
    fn fetch(&mut self, key: &str) -> Result<String, DataError> {
        if let Some(value) = self.cache.get(key) {
            self.hits += 1;
            return Ok(value.clone());
        }
        self.misses += 1;
        let value = self.inner.fetch(key)?;
        self.cache.insert(key.to_string(), value.clone());
        Ok(value)
    }
}

/// Lets only allow-listed callers through to the inner service.
#[derive(Debug, Clone)]
pub struct AccessControlProxy<S: DataService> {
    inner: S,
    caller: String,
    allowed: BTreeSet<String>,
}

impl<S: DataService> AccessControlProxy<S> {
    /// Wraps `inner`; `caller` is who is making requests through this proxy.
    pub fn new(inner: S, caller: &str, allowed: &[&str]) -> Self {
        AccessControlProxy {
            inner,
            caller: caller.to_string(),
            allowed: allowed.iter().map(|s| s.to_string()).collect(),
        }
    }

    /// Switches the identity used for the next requests.
    pub fn set_caller(&mut self, caller: &str) {
        self.caller = caller.to_string();
    }

    /// The wrapped service.
    pub fn inner(&self) -> &S {
        &self.inner
    }
}

impl<S: DataService> DataService for AccessControlProxy<S> {
    fn fetch(&mut self, key: &str) -> Result<String, DataError> {
        // Check *before* delegating, so denied calls never cost a backend call.
        if !self.allowed.contains(&self.caller) {
            return Err(DataError::AccessDenied(self.caller.clone()));
        }
        self.inner.fetch(key)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn backend() -> SlowDataService {
        SlowDataService::new(&[("a", "1"), ("b", "2")])
    }

    #[test]
    fn backend_counts_every_call() {
        let mut svc = backend();
        assert_eq!(svc.fetch("a").unwrap(), "1");
        assert_eq!(svc.fetch("zz"), Err(DataError::NotFound("zz".into())));
        assert_eq!(svc.call_count(), 2);
    }

    #[test]
    fn cache_hit_skips_backend() {
        let mut proxy = CachingProxy::new(backend());
        for _ in 0..5 {
            assert_eq!(proxy.fetch("a").unwrap(), "1");
        }
        assert_eq!(proxy.inner().call_count(), 1);
        assert_eq!((proxy.hits(), proxy.misses()), (4, 1));
    }

    #[test]
    fn errors_are_not_cached() {
        let mut proxy = CachingProxy::new(backend());
        assert!(proxy.fetch("c").is_err());
        proxy.inner_mut().update("c", "3");
        assert_eq!(proxy.fetch("c").unwrap(), "3");
        assert_eq!(proxy.inner().call_count(), 2);
    }

    #[test]
    fn invalidate_forces_a_refetch() {
        let mut proxy = CachingProxy::new(backend());
        proxy.fetch("a").unwrap();
        proxy.inner_mut().update("a", "new");
        assert_eq!(proxy.fetch("a").unwrap(), "1"); // stale, by design
        proxy.invalidate("a");
        assert_eq!(proxy.fetch("a").unwrap(), "new");
    }

    #[test]
    fn access_control_blocks_before_backend() {
        let mut proxy = AccessControlProxy::new(backend(), "mallory", &["admin"]);
        assert_eq!(
            proxy.fetch("a"),
            Err(DataError::AccessDenied("mallory".into()))
        );
        assert_eq!(proxy.inner().call_count(), 0);
        proxy.set_caller("admin");
        assert_eq!(proxy.fetch("a").unwrap(), "1");
    }

    #[test]
    fn proxies_stack() {
        let mut stack = AccessControlProxy::new(CachingProxy::new(backend()), "admin", &["admin"]);
        stack.fetch("b").unwrap();
        stack.fetch("b").unwrap();
        assert_eq!(stack.inner().inner().call_count(), 1);
        assert_eq!(stack.inner().hits(), 1);
    }
}
