//! A semaphore bulkhead for real threads: the [`crate::bulkhead::Bulkhead`]
//! idea with blocking waits, a bounded FIFO wait queue and a wait timeout.
//!
//! ```text
//! let permit = sem.acquire(Duration::from_millis(50))?;  // Err(Rejection) if full
//! let result = call_the_dependency();
//! permit.finish(timed_out);                               // feeds the limit
//! ```
//!
//! * A permit is released when the [`Permit`] is dropped, so a panic or an
//!   early return cannot leak a slot.
//! * At most `max_waiting` callers wait; the next one is rejected at once.
//!   Waiting callers are served in arrival order (a ticket queue), and a
//!   waiter gives up after `max_wait`.
//! * The limit is a [`Limit`], so the gateway can use a fixed size or an
//!   adaptive one; [`Permit::finish`] reports the call's round-trip time.
//!
//! This is what the HTTP gateway in [`crate::server`] uses for its
//! per-dependency pools.
//!
//! Author: Animesh Kumar Dubey

use crate::bulkhead::Reason;
use crate::limit::Limit;
use std::collections::VecDeque;
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant};

struct State {
    limit: Box<dyn Limit>,
    in_flight: usize,
    waiting: VecDeque<u64>,
    next_ticket: u64,
    admitted: u64,
    rejected_full: u64,
    rejected_timeout: u64,
}

/// A snapshot of a semaphore's state.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Snapshot {
    /// The pool's name.
    pub name: String,
    /// `fixed`, `aimd` or `gradient`.
    pub kind: &'static str,
    /// Current limit.
    pub limit: usize,
    /// Permits held.
    pub in_flight: usize,
    /// Callers waiting.
    pub waiting: usize,
    /// Wait-queue bound.
    pub max_waiting: usize,
    /// Calls that got a permit.
    pub admitted: u64,
    /// Calls refused because the pool and the queue were full.
    pub rejected_full: u64,
    /// Calls that waited `max_wait` without getting a permit.
    pub rejected_timeout: u64,
}

/// A thread-safe semaphore bulkhead.
pub struct Semaphore {
    name: String,
    max_waiting: usize,
    state: Mutex<State>,
    cv: Condvar,
}

/// Why [`Semaphore::acquire`] failed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Rejection(pub Reason);

impl Semaphore {
    /// A pool called `name` with this limit and wait-queue bound.
    pub fn new(name: &str, limit: Box<dyn Limit>, max_waiting: usize) -> Arc<Self> {
        Arc::new(Semaphore {
            name: name.to_string(),
            max_waiting,
            state: Mutex::new(State {
                limit,
                in_flight: 0,
                waiting: VecDeque::new(),
                next_ticket: 0,
                admitted: 0,
                rejected_full: 0,
                rejected_timeout: 0,
            }),
            cv: Condvar::new(),
        })
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        // Every update under this lock is a counter change; a panic in a
        // caller cannot leave it half done, so a poisoned lock is usable.
        self.state.lock().unwrap_or_else(|p| p.into_inner())
    }

    /// The pool's name.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// Take a permit now, or wait up to `max_wait` in the FIFO queue.
    pub fn acquire(self: &Arc<Self>, max_wait: Duration) -> Result<Permit, Rejection> {
        let mut st = self.lock();
        if st.in_flight < st.limit.limit() && st.waiting.is_empty() {
            return Ok(self.grant(&mut st));
        }
        if st.waiting.len() >= self.max_waiting || max_wait.is_zero() {
            st.rejected_full += 1;
            return Err(Rejection(Reason::Full));
        }
        let ticket = st.next_ticket;
        st.next_ticket += 1;
        st.waiting.push_back(ticket);
        let deadline = Instant::now() + max_wait;
        loop {
            if st.waiting.front() == Some(&ticket) && st.in_flight < st.limit.limit() {
                st.waiting.pop_front();
                let permit = self.grant(&mut st);
                // The next waiter may be able to go too (the limit grew).
                self.cv.notify_all();
                return Ok(permit);
            }
            let now = Instant::now();
            if now >= deadline {
                st.waiting.retain(|t| *t != ticket);
                st.rejected_timeout += 1;
                self.cv.notify_all();
                return Err(Rejection(Reason::QueueTimeout));
            }
            st = self
                .cv
                .wait_timeout(st, deadline - now)
                .unwrap_or_else(|p| p.into_inner())
                .0;
        }
    }

    fn grant(self: &Arc<Self>, st: &mut State) -> Permit {
        st.in_flight += 1;
        st.admitted += 1;
        Permit {
            sem: self.clone(),
            started: Instant::now(),
            done: false,
        }
    }

    fn release(&self, sample: Option<(u64, bool)>) {
        let mut st = self.lock();
        if let Some((rtt_us, dropped)) = sample {
            let n = st.in_flight;
            st.limit.on_sample(rtt_us, n, dropped);
        }
        st.in_flight -= 1;
        drop(st);
        self.cv.notify_all();
    }

    /// The current state.
    pub fn snapshot(&self) -> Snapshot {
        let st = self.lock();
        Snapshot {
            name: self.name.clone(),
            kind: st.limit.name(),
            limit: st.limit.limit(),
            in_flight: st.in_flight,
            waiting: st.waiting.len(),
            max_waiting: self.max_waiting,
            admitted: st.admitted,
            rejected_full: st.rejected_full,
            rejected_timeout: st.rejected_timeout,
        }
    }
}

/// A held permit. Dropping it releases the slot (without a latency
/// sample); [`Permit::finish`] releases it and reports the call.
pub struct Permit {
    sem: Arc<Semaphore>,
    started: Instant,
    done: bool,
}

impl Permit {
    /// Release the permit and report the call: its round-trip time is the
    /// time since the permit was granted; `dropped` marks a timeout or an
    /// error from the dependency.
    pub fn finish(mut self, dropped: bool) {
        self.done = true;
        let rtt = self.started.elapsed().as_micros() as u64;
        self.sem.release(Some((rtt, dropped)));
    }
}

impl Drop for Permit {
    fn drop(&mut self) {
        if !self.done {
            self.sem.release(None);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::limit::{AimdLimit, FixedLimit};
    use std::sync::mpsc;
    use std::thread;

    fn wait_until(sem: &Semaphore, pred: impl Fn(&Snapshot) -> bool) {
        // Polls the state; never asserts on how long it took.
        for _ in 0..2_000 {
            if pred(&sem.snapshot()) {
                return;
            }
            thread::sleep(Duration::from_millis(1));
        }
        panic!("state never reached: {:?}", sem.snapshot());
    }

    #[test]
    fn permits_queue_and_rejections() {
        let sem = Semaphore::new("dep_c", Box::new(FixedLimit(2)), 1);
        let a = sem.acquire(Duration::ZERO).unwrap();
        let b = sem.acquire(Duration::ZERO).unwrap();
        // Full, and a zero wait means "do not queue".
        assert_eq!(
            sem.acquire(Duration::ZERO).err(),
            Some(Rejection(Reason::Full))
        );
        // One waiter is allowed; it gets the permit when `a` is dropped.
        let (tx, rx) = mpsc::channel();
        let s2 = sem.clone();
        let waiter = thread::spawn(move || {
            let p = s2.acquire(Duration::from_secs(30)).unwrap();
            tx.send(()).unwrap();
            p.finish(false);
        });
        wait_until(&sem, |s| s.waiting == 1);
        // The queue (1) is full now.
        assert_eq!(
            sem.acquire(Duration::from_secs(30)).err(),
            Some(Rejection(Reason::Full))
        );
        drop(a);
        rx.recv().unwrap();
        waiter.join().unwrap();
        b.finish(false);
        let s = sem.snapshot();
        assert_eq!(
            (s.in_flight, s.waiting, s.admitted, s.rejected_full),
            (0, 0, 3, 2)
        );
        assert_eq!((s.name.as_str(), s.kind, s.limit), ("dep_c", "fixed", 2));
    }

    #[test]
    fn a_waiter_times_out() {
        let sem = Semaphore::new("x", Box::new(FixedLimit(1)), 4);
        let _held = sem.acquire(Duration::ZERO).unwrap();
        assert_eq!(
            sem.acquire(Duration::from_millis(5)).err(),
            Some(Rejection(Reason::QueueTimeout))
        );
        let s = sem.snapshot();
        assert_eq!((s.waiting, s.rejected_timeout), (0, 1));
    }

    #[test]
    fn waiters_are_served_in_order() {
        let sem = Semaphore::new("x", Box::new(FixedLimit(1)), 8);
        let held = sem.acquire(Duration::ZERO).unwrap();
        let order = Arc::new(Mutex::new(Vec::new()));
        let mut handles = Vec::new();
        for i in 0..4 {
            let (s, o) = (sem.clone(), order.clone());
            handles.push(thread::spawn(move || {
                let p = s.acquire(Duration::from_secs(30)).unwrap();
                o.lock().unwrap().push(i);
                drop(p);
            }));
            // Make the arrival order certain before starting the next one.
            wait_until(&sem, |st| st.waiting == i + 1);
        }
        drop(held);
        for h in handles {
            h.join().unwrap();
        }
        assert_eq!(*order.lock().unwrap(), vec![0, 1, 2, 3]);
    }

    #[test]
    fn finish_feeds_an_adaptive_limit() {
        let sem = Semaphore::new("x", Box::new(AimdLimit::new(4, 1, 10, 1_000_000)), 0);
        for _ in 0..3 {
            let p = sem.acquire(Duration::ZERO).unwrap();
            p.finish(true); // three drops: 4 -> 3.6 -> 3.24 -> 2.9
        }
        assert_eq!(sem.snapshot().limit, 2);
        assert_eq!(sem.snapshot().kind, "aimd");
    }

    #[test]
    fn a_panicking_caller_still_releases() {
        let sem = Semaphore::new("x", Box::new(FixedLimit(1)), 0);
        let s2 = sem.clone();
        let r = thread::spawn(move || {
            let _p = s2.acquire(Duration::ZERO).unwrap();
            panic!("dependency client crashed");
        })
        .join();
        assert!(r.is_err());
        assert_eq!(sem.snapshot().in_flight, 0);
        assert!(sem.acquire(Duration::ZERO).is_ok());
    }
}
