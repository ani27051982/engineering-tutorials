//! The thread-pool bulkhead: each dependency gets its own worker threads
//! and its own bounded queue, so a slow dependency can only block its own
//! threads (the model of Hystrix's thread-pool isolation).
//!
//! ```text
//! submit(job)   workers + queue have room  -> Ok(receiver for the result)
//!               all workers busy, queue full -> Err(Rejected)  (fail fast)
//! ```
//!
//! Compared with a semaphore bulkhead ([`crate::semaphore`]):
//!
//! * **Pro:** the caller's thread never runs the call, so the caller can
//!   time out and move on even if the call never returns (a hung socket
//!   read holds a pool thread, not a request thread).
//! * **Con:** a thread per slot (memory, context switches) and a hand-off
//!   per call. Semaphores cost a counter, which is why most modern
//!   libraries (resilience4j, Envoy's circuit-breaker thresholds) default to
//!   semaphores and keep thread pools for blocking clients.
//!
//! Admission is counted with an atomic (`outstanding <= workers + queue`),
//! not by the channel, so exactly `workers + queue` jobs are accepted while
//! the workers are busy, whatever the thread timing. A job's slot is freed
//! before its result is sent, so a caller that has its answer may submit
//! the next job at once.
//!
//! Dropping the pool waits: the queued jobs still run and the threads are
//! joined. A job that hangs for ever therefore blocks whoever drops the
//! pool, so keep the pool for the life of the process, or give the client a
//! timeout of its own.
//!
//! Author: Animesh Kumar Dubey

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};

type Job = Box<dyn FnOnce() + Send + 'static>;

/// The job was refused: every worker is busy and the queue is full.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Rejected;

struct Shared {
    outstanding: AtomicUsize,
    active: AtomicUsize,
    completed: AtomicU64,
    rejected: AtomicU64,
}

/// A fixed pool of worker threads with a bounded queue.
pub struct ThreadPoolBulkhead {
    name: String,
    workers: usize,
    max_queue: usize,
    tx: Option<Sender<Job>>,
    handles: Vec<JoinHandle<()>>,
    shared: Arc<Shared>,
}

/// Counters of a thread pool.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PoolStats {
    /// Jobs running.
    pub active: usize,
    /// Jobs accepted and not yet started.
    pub queued: usize,
    /// Jobs finished.
    pub completed: u64,
    /// Jobs refused.
    pub rejected: u64,
}

impl ThreadPoolBulkhead {
    /// A pool called `name` with `workers` threads and room for `max_queue`
    /// waiting jobs.
    pub fn new(name: &str, workers: usize, max_queue: usize) -> Self {
        assert!(workers > 0, "a pool needs at least one thread");
        let (tx, rx) = mpsc::channel::<Job>();
        let rx = Arc::new(Mutex::new(rx));
        let shared = Arc::new(Shared {
            outstanding: AtomicUsize::new(0),
            active: AtomicUsize::new(0),
            completed: AtomicU64::new(0),
            rejected: AtomicU64::new(0),
        });
        let handles = (0..workers)
            .map(|i| {
                let (rx, shared): (Arc<Mutex<Receiver<Job>>>, _) = (rx.clone(), shared.clone());
                thread::Builder::new()
                    .name(format!("{name}-{i}"))
                    .spawn(move || loop {
                        let job = {
                            let guard = rx.lock().unwrap_or_else(|p| p.into_inner());
                            guard.recv()
                        };
                        let Ok(job) = job else { return };
                        shared.active.fetch_add(1, Ordering::SeqCst);
                        // `submit` catches a panic of the caller's code; this
                        // one is for a result whose own `Drop` panics when
                        // nobody waits for it. Neither may kill the worker.
                        let _ = catch_unwind(AssertUnwindSafe(job));
                    })
                    .expect("spawn worker")
            })
            .collect();
        ThreadPoolBulkhead {
            name: name.to_string(),
            workers,
            max_queue,
            tx: Some(tx),
            handles,
            shared,
        }
    }

    /// The pool's name.
    pub fn name(&self) -> &str {
        &self.name
    }

    /// Run `f` on a pool thread; the receiver yields its result.
    pub fn submit<R: Send + 'static>(
        &self,
        f: impl FnOnce() -> R + Send + 'static,
    ) -> Result<Receiver<R>, Rejected> {
        let cap = self.workers + self.max_queue;
        let outstanding = &self.shared.outstanding;
        let mut n = outstanding.load(Ordering::SeqCst);
        loop {
            if n >= cap {
                self.shared.rejected.fetch_add(1, Ordering::SeqCst);
                return Err(Rejected);
            }
            // Check and add in one step: if another submit was faster, look
            // at the new count and decide again.
            match outstanding.compare_exchange_weak(n, n + 1, Ordering::SeqCst, Ordering::SeqCst) {
                Ok(_) => break,
                Err(now) => n = now,
            }
        }
        let (rtx, rrx) = mpsc::channel();
        let shared = self.shared.clone();
        let job: Job = Box::new(move || {
            // A panicking job must not leak its slot.
            let result = catch_unwind(AssertUnwindSafe(f));
            // Free the slot first, then send: the other way round, a caller
            // that has its answer finds the idle pool still full.
            shared.active.fetch_sub(1, Ordering::SeqCst);
            shared.outstanding.fetch_sub(1, Ordering::SeqCst);
            shared.completed.fetch_add(1, Ordering::SeqCst);
            if let Ok(r) = result {
                let _ = rtx.send(r);
            }
        });
        self.tx
            .as_ref()
            .expect("pool is running")
            .send(job)
            .expect("workers alive");
        Ok(rrx)
    }

    /// Current counters.
    pub fn stats(&self) -> PoolStats {
        let active = self.shared.active.load(Ordering::SeqCst);
        let outstanding = self.shared.outstanding.load(Ordering::SeqCst);
        PoolStats {
            active,
            queued: outstanding.saturating_sub(active),
            completed: self.shared.completed.load(Ordering::SeqCst),
            rejected: self.shared.rejected.load(Ordering::SeqCst),
        }
    }
}

impl Drop for ThreadPoolBulkhead {
    /// Runs what is queued and joins the threads, so it takes as long as the
    /// slowest job (see the module comment).
    fn drop(&mut self) {
        // Closing the channel ends every worker's loop once the queue is empty.
        self.tx.take();
        for h in self.handles.drain(..) {
            let _ = h.join();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    fn wait_for(pool: &ThreadPoolBulkhead, pred: impl Fn(&PoolStats) -> bool) {
        for _ in 0..2_000 {
            if pred(&pool.stats()) {
                return;
            }
            thread::sleep(Duration::from_millis(1));
        }
        panic!("never reached: {:?}", pool.stats());
    }

    #[test]
    fn accepts_workers_plus_queue_then_rejects() {
        let pool = ThreadPoolBulkhead::new("payments", 2, 3);
        let gate = Arc::new((Mutex::new(false), std::sync::Condvar::new()));
        let mut results = Vec::new();
        let mut rejected = 0;
        for i in 0..8u32 {
            let g = gate.clone();
            match pool.submit(move || {
                let (m, cv) = &*g;
                let mut open = m.lock().unwrap();
                while !*open {
                    open = cv.wait(open).unwrap();
                }
                i * 10
            }) {
                Ok(rx) => results.push(rx),
                Err(Rejected) => rejected += 1,
            }
        }
        assert_eq!((results.len(), rejected), (5, 3));
        wait_for(&pool, |s| s.active == 2 && s.queued == 3);
        {
            let (m, cv) = &*gate;
            *m.lock().unwrap() = true;
            cv.notify_all();
        }
        let got: Vec<u32> = results.into_iter().map(|r| r.recv().unwrap()).collect();
        assert_eq!(got, vec![0, 10, 20, 30, 40]);
        wait_for(&pool, |s| s.completed == 5);
        assert_eq!(pool.stats().rejected, 3);
        assert_eq!(pool.name(), "payments");
    }

    #[test]
    fn a_panicking_job_frees_its_slot() {
        let pool = ThreadPoolBulkhead::new("x", 1, 0);
        let rx = pool.submit(|| -> u32 { panic!("boom") }).unwrap();
        assert!(rx.recv().is_err(), "no result from a panicked job");
        wait_for(&pool, |s| s.completed == 1);
        assert_eq!(pool.submit(|| 7).unwrap().recv().unwrap(), 7);
    }
}
