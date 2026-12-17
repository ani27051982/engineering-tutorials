//! # Job sequencing with deadlines
//!
//! Each job takes one unit of time and pays its profit only if it finishes
//! by its deadline. Greedy: most profitable first, each in the latest free
//! slot before its deadline. O(n log n) for the sort plus the slot search.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

/// A job that cannot be scheduled by the rules.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum JobSequencingError {
    /// A deadline below 1: slot 1 is the first one, so the job fits nowhere.
    DeadlineBelowOne {
        /// The job's id.
        id: String,
        /// Its deadline.
        deadline: i64,
    },
    /// A negative profit.
    NegativeProfit {
        /// The job's id.
        id: String,
        /// Its profit.
        profit: i64,
    },
}

impl fmt::Display for JobSequencingError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::DeadlineBelowOne { id, deadline } => {
                write!(f, "job {id:?} has deadline {deadline}, the first slot is 1")
            }
            Self::NegativeProfit { id, profit } => {
                write!(f, "job {id:?} has negative profit {profit}")
            }
        }
    }
}

impl std::error::Error for JobSequencingError {}

/// The result of [`job_sequencing`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct JobSchedule {
    /// Sum of the scheduled jobs' profits (the maximum possible).
    pub profit: i64,
    /// Number of scheduled jobs (`schedule.len()`).
    pub count: usize,
    /// Ids of the scheduled jobs in slot order (empty slots omitted).
    pub schedule: Vec<String>,
}

/// Schedules jobs `(id, deadline, profit)` to maximise total profit. Each
/// job takes one unit slot; slot `t` (t = 1, 2, …) may hold a job whose
/// deadline is `>= t`.
///
/// 1. Order jobs by profit, highest first (ties: input order).
/// 2. Put each job in the **latest** free slot `t <= deadline`; skip it if
///    there is none. The latest slot leaves the early slots free for jobs
///    with tighter deadlines (the earliest free slot would lose profit).
///
/// The slots are a `BTreeMap` of occupied slot -> job, so a deadline of
/// 10⁹ costs nothing extra; finding the latest free slot walks down past at
/// most n occupied ones. (The classic version is an array of `max deadline`
/// slots; a disjoint-set "next free slot" structure makes the search
/// nearly O(1).)
///
/// O(n log n) for the sort plus O(n² log n) worst case for the slot search.
///
/// # Errors
/// [`JobSequencingError`] for the first job with a deadline `< 1` or a
/// profit `< 0`. Zero-profit jobs are allowed and still take a free slot.
///
/// ```
/// use dsa::algorithms::greedy::jobsequencing::job_sequencing;
/// let jobs = [("a", 2, 100), ("b", 1, 19), ("c", 2, 27), ("d", 1, 25), ("e", 3, 15)];
/// let plan = job_sequencing(&jobs).unwrap();
/// assert_eq!(plan.profit, 142);
/// assert_eq!(plan.schedule, ["c", "a", "e"]);
/// ```
pub fn job_sequencing(jobs: &[(&str, i64, i64)]) -> Result<JobSchedule, JobSequencingError> {
    for &(id, deadline, profit) in jobs {
        if deadline < 1 {
            return Err(JobSequencingError::DeadlineBelowOne {
                id: id.to_string(),
                deadline,
            });
        }
        if profit < 0 {
            return Err(JobSequencingError::NegativeProfit {
                id: id.to_string(),
                profit,
            });
        }
    }
    let mut order: Vec<usize> = (0..jobs.len()).collect();
    // Stable sort: equal profits keep input order.
    order.sort_by_key(|&i| std::cmp::Reverse(jobs[i].2));

    let mut slots: BTreeMap<i64, usize> = BTreeMap::new();
    for i in order {
        let mut t = jobs[i].1;
        while t >= 1 && slots.contains_key(&t) {
            t -= 1;
        }
        if t >= 1 {
            slots.insert(t, i);
        }
    }
    // BTreeMap iterates in slot order.
    let schedule: Vec<String> = slots.values().map(|&i| jobs[i].0.to_string()).collect();
    Ok(JobSchedule {
        // Saturating: a sum past i64::MAX stays i64::MAX instead of panicking.
        profit: slots
            .values()
            .fold(0i64, |total, &i| total.saturating_add(jobs[i].2)),
        count: schedule.len(),
        schedule,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ids(jobs: &[(&str, i64, i64)]) -> (i64, Vec<String>) {
        let plan = job_sequencing(jobs).expect("valid jobs");
        assert_eq!(plan.count, plan.schedule.len());
        (plan.profit, plan.schedule)
    }

    #[test]
    fn classic_example() {
        let jobs = [
            ("a", 2, 100),
            ("b", 1, 19),
            ("c", 2, 27),
            ("d", 1, 25),
            ("e", 3, 15),
        ];
        assert_eq!(ids(&jobs), (142, vec!["c".into(), "a".into(), "e".into()]));
    }

    #[test]
    fn empty_input() {
        assert_eq!(
            job_sequencing(&[]),
            Ok(JobSchedule {
                profit: 0,
                count: 0,
                schedule: vec![]
            })
        );
    }

    #[test]
    fn latest_free_slot_keeps_early_slots_open() {
        let jobs = [("a", 4, 20), ("b", 1, 10), ("c", 1, 40), ("d", 1, 30)];
        assert_eq!(ids(&jobs), (60, vec!["c".into(), "a".into()]));
    }

    #[test]
    fn profit_ties_keep_input_order() {
        let jobs = [("a", 2, 10), ("b", 2, 10), ("c", 2, 10)];
        assert_eq!(ids(&jobs), (20, vec!["b".into(), "a".into()]));
    }

    #[test]
    fn huge_deadline_needs_no_huge_array() {
        let jobs = [("far", 1_000_000_000_000, 5), ("near", 1, 3)];
        assert_eq!(ids(&jobs), (8, vec!["near".into(), "far".into()]));
    }

    #[test]
    fn zero_profit_jobs_are_scheduled() {
        let jobs = [("a", 1, 0), ("b", 2, 5)];
        assert_eq!(ids(&jobs), (5, vec!["a".into(), "b".into()]));
    }

    #[test]
    fn errors() {
        assert_eq!(
            job_sequencing(&[("a", 0, 5)]),
            Err(JobSequencingError::DeadlineBelowOne {
                id: "a".into(),
                deadline: 0
            })
        );
        let err = job_sequencing(&[("a", 1, -5)]).unwrap_err();
        assert_eq!(err.to_string(), "job \"a\" has negative profit -5");
    }
}
