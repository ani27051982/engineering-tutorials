//! # Singleton
//!
//! One shared instance of [`AppConfig`] for the whole process, created lazily
//! on first use and safe to reach from many threads at once.
//!
//! ## How it is built
//!
//! The global lives in a `static Mutex<Option<Arc<AppConfig>>>`:
//!
//! * `Mutex` makes "check if it exists, otherwise create it" one atomic step,
//!   so two threads racing on the first call still create exactly one value.
//! * `Option` is the "not created yet" state, which is what makes it *lazy*.
//! * `Arc` lets every caller keep a handle without holding the lock.
//!
//! `std::sync::OnceLock` is the more idiomatic way to write a lazy global in
//! Rust, but a `OnceLock` in a `static` can never be emptied again (`take`
//! needs `&mut`), so it would make the documented test-only
//! [`AppConfig::reset_for_tests`] impossible. That is the first lesson of this
//! module: **singletons fight testability**. Global state leaks between tests, hides dependencies (nothing in a function signature
//! says it reads the config) and forces tests to run one at a time.
//!
//! The usual cure is to create the value once in `main` and pass `&AppConfig`
//! (or an `Arc`) down explicitly. Use a singleton only for things that are
//! truly process-wide, such as a logger.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError, RwLock};

/// The single shared instance. `None` until the first call to [`AppConfig::global`].
static INSTANCE: Mutex<Option<Arc<AppConfig>>> = Mutex::new(None);

/// How many times the constructor ran. Tests read it to prove laziness and
/// that racing threads never build a second instance.
static CREATIONS: AtomicUsize = AtomicUsize::new(0);

/// Process-wide application settings, reachable through [`AppConfig::global`].
///
/// Settings are stored behind an `RwLock` so that the shared instance can be
/// read by many threads at once and still be changed at run time.
#[derive(Debug)]
pub struct AppConfig {
    settings: RwLock<BTreeMap<String, String>>,
}

/// Locks a mutex and keeps going even if another thread panicked while holding
/// it. The data inside is plain settings, so a half-finished write cannot
/// break an invariant; refusing to work forever would be worse.
fn lock_instance() -> MutexGuard<'static, Option<Arc<AppConfig>>> {
    INSTANCE.lock().unwrap_or_else(PoisonError::into_inner)
}

impl AppConfig {
    /// Builds the default configuration. Private: the only way to get an
    /// `AppConfig` is through [`AppConfig::global`], which is what makes it a
    /// singleton.
    fn new() -> Self {
        CREATIONS.fetch_add(1, Ordering::SeqCst);
        let defaults = [
            ("app.name", "tutorials"),
            ("db.pool_size", "10"),
            ("log.level", "info"),
        ];
        let settings = defaults
            .iter()
            .map(|(k, v)| (k.to_string(), v.to_string()))
            .collect();
        AppConfig {
            settings: RwLock::new(settings),
        }
    }

    /// Returns the shared instance, creating it on the first call.
    ///
    /// Thread-safe: concurrent first calls create exactly one instance,
    /// because the existence check and the creation happen under one lock.
    ///
    /// ```
    /// use designpatterns::creational::singleton::AppConfig;
    /// let a = AppConfig::global();
    /// let b = AppConfig::global();
    /// assert!(std::sync::Arc::ptr_eq(&a, &b));
    /// ```
    pub fn global() -> Arc<AppConfig> {
        let mut slot = lock_instance();
        slot.get_or_insert_with(|| Arc::new(AppConfig::new()))
            .clone()
    }

    /// Reads one setting, or `None` if the key is unknown.
    pub fn get(&self, key: &str) -> Option<String> {
        self.settings
            .read()
            .unwrap_or_else(PoisonError::into_inner)
            .get(key)
            .cloned()
    }

    /// Changes (or adds) one setting. Every holder of the singleton sees the change,
    /// which is exactly the hidden coupling that makes singletons hard to test.
    pub fn set(&self, key: &str, value: &str) {
        self.settings
            .write()
            .unwrap_or_else(PoisonError::into_inner)
            .insert(key.to_string(), value.to_string());
    }

    /// All settings as a sorted list of `(key, value)` pairs.
    pub fn entries(&self) -> Vec<(String, String)> {
        self.settings
            .read()
            .unwrap_or_else(PoisonError::into_inner)
            .iter()
            .map(|(k, v)| (k.clone(), v.clone()))
            .collect()
    }

    /// How many times an `AppConfig` has been constructed in this process.
    pub fn creation_count() -> usize {
        CREATIONS.load(Ordering::SeqCst)
    }

    /// **Test-only.** Drops the shared instance so the next
    /// [`AppConfig::global`] builds a fresh one with default settings.
    ///
    /// Handles that callers already hold stay valid (they are `Arc`s) but are
    /// no longer *the* singleton. Production code must never call this; it
    /// exists because without it every test would see the mutations of the
    /// tests that ran before it.
    pub fn reset_for_tests() {
        *lock_instance() = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::thread;

    /// The singleton is global, but `cargo test` runs tests on several threads.
    /// Every test here takes this lock so they cannot see each other's state.
    /// Needing this lock *is* the testability cost the module docs describe.
    static SERIAL: Mutex<()> = Mutex::new(());

    fn serial() -> MutexGuard<'static, ()> {
        SERIAL.lock().unwrap_or_else(PoisonError::into_inner)
    }

    #[test]
    fn global_returns_the_same_instance() {
        let _guard = serial();
        AppConfig::reset_for_tests();
        let a = AppConfig::global();
        let b = AppConfig::global();
        assert!(Arc::ptr_eq(&a, &b));
    }

    #[test]
    fn creation_is_lazy_and_happens_once() {
        let _guard = serial();
        let before = AppConfig::creation_count();
        AppConfig::reset_for_tests();
        // Nothing was built by the reset itself.
        assert_eq!(AppConfig::creation_count(), before);
        let _ = AppConfig::global();
        let _ = AppConfig::global();
        assert_eq!(AppConfig::creation_count(), before + 1);
    }

    #[test]
    fn defaults_are_loaded() {
        let _guard = serial();
        AppConfig::reset_for_tests();
        let cfg = AppConfig::global();
        assert_eq!(cfg.get("log.level").as_deref(), Some("info"));
        assert_eq!(cfg.get("missing"), None);
        assert_eq!(cfg.entries().len(), 3);
    }

    #[test]
    fn changes_are_visible_through_every_handle() {
        let _guard = serial();
        AppConfig::reset_for_tests();
        AppConfig::global().set("log.level", "debug");
        assert_eq!(
            AppConfig::global().get("log.level").as_deref(),
            Some("debug")
        );
    }

    #[test]
    fn reset_gives_fresh_defaults() {
        let _guard = serial();
        AppConfig::reset_for_tests();
        let old = AppConfig::global();
        old.set("log.level", "trace");
        AppConfig::reset_for_tests();
        let fresh = AppConfig::global();
        assert!(!Arc::ptr_eq(&old, &fresh));
        assert_eq!(fresh.get("log.level").as_deref(), Some("info"));
    }

    #[test]
    fn racing_threads_create_exactly_one_instance() {
        let _guard = serial();
        AppConfig::reset_for_tests();
        let before = AppConfig::creation_count();
        let handles: Vec<_> = (0..16).map(|_| thread::spawn(AppConfig::global)).collect();
        let instances: Vec<Arc<AppConfig>> = handles
            .into_iter()
            .map(|h| h.join().expect("thread panicked"))
            .collect();
        assert_eq!(AppConfig::creation_count(), before + 1);
        assert!(instances.windows(2).all(|w| Arc::ptr_eq(&w[0], &w[1])));
    }
}
