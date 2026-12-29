//! Request coalescing ("single flight"): when many requests miss the same
//! key at the same time, one of them (the leader) fetches it and the rest
//! wait for its answer.
//!
//! This is the database's main protection. A popular key that expires, or
//! an L2 node that dies, turns every concurrent read of its keys into a
//! database query; the database slows down, so each query takes longer, so
//! more reads pile up behind the miss, so even more queries go out: a
//! stampede that feeds itself. With coalescing, each application instance
//! sends at most one query per key at a time, however many reads are
//! waiting (`concurrent_misses_on_one_instance_make_one_database_query`).
//! (Two for a moment after a write to the key: see `forget` below.)
//!
//! [`SingleFlight`] is the thread version the HTTP service uses. If the
//! leader panics, the waiters are woken and one of them becomes the new
//! leader, instead of waiting forever
//! (`regression_singleflight_waiters_hang_when_the_leader_panics`).
//!
//! A running call may have read its value before a write that the caller
//! already knows about. The write path therefore calls
//! [`SingleFlight::forget`]: callers already waiting keep the old call's
//! answer (they started before the news), later callers start a new one
//! (`regression_reader_joins_a_fetch_from_before_the_write`). The
//! simulation has its own virtual-time version in [`crate::sim`].
//!
//! Author: Animesh Kumar Dubey

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};

#[derive(Debug)]
enum State<R> {
    Running,
    Done(R),
    Abandoned,
}

#[derive(Debug)]
struct Flight<R> {
    state: Mutex<State<R>>,
    cv: Condvar,
    waiters: AtomicU64,
}

/// Coalesces concurrent calls for the same key.
#[derive(Debug)]
pub struct SingleFlight<R> {
    flights: Mutex<HashMap<u64, Arc<Flight<R>>>>,
    leaders: AtomicU64,
    coalesced: AtomicU64,
}

impl<R> Default for SingleFlight<R> {
    fn default() -> Self {
        SingleFlight {
            flights: Mutex::new(HashMap::new()),
            leaders: AtomicU64::new(0),
            coalesced: AtomicU64::new(0),
        }
    }
}

/// Marks the flight abandoned if the leader unwinds before finishing.
struct LeaderGuard<'a, R> {
    sf: &'a SingleFlight<R>,
    key: u64,
    flight: Arc<Flight<R>>,
    done: bool,
}

impl<R> Drop for LeaderGuard<'_, R> {
    fn drop(&mut self) {
        if !self.done {
            *self.flight.state.lock().unwrap_or_else(|p| p.into_inner()) = State::Abandoned;
            self.sf.remove(self.key, &self.flight);
            self.flight.cv.notify_all();
        }
    }
}

impl<R> SingleFlight<R> {
    fn remove(&self, key: u64, flight: &Arc<Flight<R>>) {
        let mut m = self.flights.lock().unwrap_or_else(|p| p.into_inner());
        if m.get(&key).is_some_and(|f| Arc::ptr_eq(f, flight)) {
            m.remove(&key);
        }
    }
}

impl<R: Clone> SingleFlight<R> {
    /// A new, empty coalescer.
    pub fn new() -> Self {
        Self::default()
    }

    /// Run `f` for `key`, or wait for the call already running for it.
    /// Returns the result and whether it was shared (this caller waited for
    /// another caller's `f`).
    pub fn run(&self, key: u64, f: impl FnOnce() -> R) -> (R, bool) {
        let mut f = Some(f);
        loop {
            let (flight, leader) = {
                let mut m = self.flights.lock().unwrap_or_else(|p| p.into_inner());
                match m.get(&key) {
                    Some(fl) => {
                        fl.waiters.fetch_add(1, Ordering::Relaxed);
                        (fl.clone(), false)
                    }
                    None => {
                        let fl = Arc::new(Flight {
                            state: Mutex::new(State::Running),
                            cv: Condvar::new(),
                            waiters: AtomicU64::new(0),
                        });
                        m.insert(key, fl.clone());
                        (fl, true)
                    }
                }
            };
            if leader {
                self.leaders.fetch_add(1, Ordering::Relaxed);
                let mut guard = LeaderGuard {
                    sf: self,
                    key,
                    flight: flight.clone(),
                    done: false,
                };
                let r = (f.take().expect("leader runs once"))();
                *flight.state.lock().unwrap_or_else(|p| p.into_inner()) = State::Done(r.clone());
                guard.done = true;
                self.remove(key, &flight);
                flight.cv.notify_all();
                return (r, false);
            }
            let st = flight.state.lock().unwrap_or_else(|p| p.into_inner());
            let st = flight
                .cv
                .wait_while(st, |s| matches!(s, State::Running))
                .unwrap_or_else(|p| p.into_inner());
            flight.waiters.fetch_sub(1, Ordering::Relaxed);
            if let State::Done(r) = &*st {
                self.coalesced.fetch_add(1, Ordering::Relaxed);
                return (r.clone(), true);
            }
            // The leader panicked: try again (one waiter becomes the leader).
        }
    }

    /// Stop sharing the call running for `key`, if there is one: it runs to
    /// its end and answers the callers already waiting, but the next caller
    /// runs its own `f`. Its waiters leave the [`SingleFlight::waiting`]
    /// count.
    pub fn forget(&self, key: u64) {
        self.flights
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .remove(&key);
    }

    /// Calls that ran `f` (leaders).
    pub fn leaders(&self) -> u64 {
        self.leaders.load(Ordering::Relaxed)
    }

    /// Calls that got another caller's result.
    pub fn coalesced(&self) -> u64 {
        self.coalesced.load(Ordering::Relaxed)
    }

    /// Callers waiting right now, over every key.
    pub fn waiting(&self) -> u64 {
        self.flights
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .values()
            .map(|f| f.waiters.load(Ordering::Relaxed))
            .sum()
    }

    /// Keys with a call running right now.
    pub fn in_flight(&self) -> usize {
        self.flights.lock().unwrap_or_else(|p| p.into_inner()).len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc;
    use std::thread;
    use std::time::Duration;

    fn wait_until(mut pred: impl FnMut() -> bool) {
        for _ in 0..4_000 {
            if pred() {
                return;
            }
            thread::sleep(Duration::from_millis(5));
        }
        panic!("condition never held");
    }

    #[test]
    fn concurrent_callers_share_one_call() {
        let sf = Arc::new(SingleFlight::<u64>::new());
        let calls = Arc::new(AtomicU64::new(0));
        let (release_tx, release_rx) = mpsc::channel::<()>();
        let release_rx = Arc::new(Mutex::new(release_rx));
        let mut handles = Vec::new();
        for _ in 0..8 {
            let (sf, calls, rx) = (sf.clone(), calls.clone(), release_rx.clone());
            handles.push(thread::spawn(move || {
                sf.run(42, || {
                    calls.fetch_add(1, Ordering::SeqCst);
                    rx.lock().unwrap().recv().unwrap();
                    7
                })
            }));
        }
        wait_until(|| sf.waiting() == 7);
        assert_eq!(sf.in_flight(), 1);
        release_tx.send(()).unwrap();
        let results: Vec<(u64, bool)> = handles.into_iter().map(|h| h.join().unwrap()).collect();
        assert!(results.iter().all(|(r, _)| *r == 7));
        assert_eq!(results.iter().filter(|(_, shared)| *shared).count(), 7);
        assert_eq!(calls.load(Ordering::SeqCst), 1);
        assert_eq!((sf.leaders(), sf.coalesced(), sf.in_flight()), (1, 7, 0));
        // A later call runs again.
        assert_eq!(sf.run(42, || 8), (8, false));
    }

    #[test]
    fn a_forgotten_call_answers_its_waiters_and_no_one_else() {
        let sf = Arc::new(SingleFlight::<u64>::new());
        let (release_tx, release_rx) = mpsc::channel::<()>();
        let leader = {
            let sf = sf.clone();
            thread::spawn(move || {
                sf.run(5, || {
                    release_rx.recv().unwrap();
                    1
                })
            })
        };
        wait_until(|| sf.in_flight() == 1);
        let waiter = {
            let sf = sf.clone();
            thread::spawn(move || sf.run(5, || 99))
        };
        wait_until(|| sf.waiting() == 1);
        sf.forget(5);
        sf.forget(6); // Nothing running: no effect.
        assert_eq!((sf.in_flight(), sf.waiting()), (0, 0));
        // A new call runs while the old one is still going, and the old
        // one's end does not remove a newer call for the same key.
        let newer = sf.run(5, || {
            release_tx.send(()).unwrap();
            wait_until(|| sf.coalesced() == 1);
            assert_eq!(sf.in_flight(), 1, "the newer call is still shared");
            2
        });
        assert_eq!(newer, (2, false));
        assert_eq!(leader.join().unwrap(), (1, false));
        assert_eq!(waiter.join().unwrap(), (1, true));
        assert_eq!((sf.leaders(), sf.in_flight()), (2, 0));
    }

    #[test]
    fn different_keys_do_not_wait_for_each_other() {
        let sf = SingleFlight::<u64>::new();
        assert_eq!(sf.run(1, || 1), (1, false));
        assert_eq!(sf.run(2, || 2), (2, false));
        assert_eq!(sf.leaders(), 2);
    }
}
