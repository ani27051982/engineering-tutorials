//! # Saga (orchestrated)
//!
//! A business transaction that spans several services cannot use one
//! database transaction. A saga splits it into steps; each step has an
//! **action** and a **compensation** that semantically undoes it (a refund
//! undoes a charge; nothing un-sends an e-mail, so you send an apology).
//!
//! The orchestrator ([`Saga::run`]) runs the actions in order. If one fails,
//! it runs the compensations of the steps that **already succeeded**, in
//! **reverse order**, and reports `COMPENSATED`. The failed step itself is not
//! compensated: it did not happen.
//!
//! Log format (`designpatterns/fixtures/regression/saga.json`):
//! `"do:<step>"`, `"fail:<step>"`, `"undo:<step>"`.
//!
//! Step closures may borrow local state (the `'a` lifetime), so a test can
//! point them at in-memory subsystems without `Rc`. Compensations are
//! infallible here; a real orchestrator persists its progress and retries
//! compensations until they succeed.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// The outcome of a saga.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SagaStatus {
    /// Every step succeeded.
    Completed,
    /// A step failed and earlier steps were compensated.
    Compensated,
}

impl SagaStatus {
    /// Upper-case name used in the fixtures.
    pub fn as_str(self) -> &'static str {
        match self {
            SagaStatus::Completed => "COMPLETED",
            SagaStatus::Compensated => "COMPENSATED",
        }
    }
}

impl fmt::Display for SagaStatus {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// What [`Saga::run`] reports.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SagaOutcome {
    /// Completed or compensated.
    pub status: SagaStatus,
    /// Every action, failure and compensation, in the order they happened.
    pub log: Vec<String>,
    /// The failing step and its error message, if any.
    pub failure: Option<(String, String)>,
}

type Action<'a> = Box<dyn FnMut() -> Result<(), String> + 'a>;
type Compensation<'a> = Box<dyn FnMut() + 'a>;

/// One named step: an action and its compensation.
struct SagaStep<'a> {
    name: String,
    action: Action<'a>,
    compensation: Compensation<'a>,
}

/// An ordered list of steps plus the orchestration logic.
///
/// ```
/// use designpatterns::microservices::saga::{Saga, SagaStatus};
/// use std::cell::Cell;
/// let stock = Cell::new(5);
/// let outcome = Saga::new()
///     .step("reserve", || { stock.set(stock.get() - 1); Ok(()) },
///                      || stock.set(stock.get() + 1))
///     .step("charge", || Err("card declined".to_string()), || {})
///     .run();
/// assert_eq!(outcome.status, SagaStatus::Compensated);
/// assert_eq!(outcome.log, vec!["do:reserve", "fail:charge", "undo:reserve"]);
/// assert_eq!(stock.get(), 5);
/// ```
#[derive(Default)]
pub struct Saga<'a> {
    steps: Vec<SagaStep<'a>>,
}

impl fmt::Debug for Saga<'_> {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let names: Vec<&str> = self.steps.iter().map(|s| s.name.as_str()).collect();
        f.debug_struct("Saga").field("steps", &names).finish()
    }
}

impl<'a> Saga<'a> {
    /// A saga with no steps.
    pub fn new() -> Self {
        Saga { steps: Vec::new() }
    }

    /// Appends a step and returns the saga for chaining.
    pub fn step(
        mut self,
        name: &str,
        action: impl FnMut() -> Result<(), String> + 'a,
        compensation: impl FnMut() + 'a,
    ) -> Self {
        self.steps.push(SagaStep {
            name: name.to_string(),
            action: Box::new(action),
            compensation: Box::new(compensation),
        });
        self
    }

    /// Step names in execution order.
    pub fn step_names(&self) -> Vec<String> {
        self.steps.iter().map(|s| s.name.clone()).collect()
    }

    /// Runs the saga once. See the module docs for the rules.
    pub fn run(&mut self) -> SagaOutcome {
        let mut log = Vec::new();
        // Indexes of steps whose action succeeded; these are the only ones to undo.
        let mut done: Vec<usize> = Vec::new();
        for (index, step) in self.steps.iter_mut().enumerate() {
            match (step.action)() {
                Ok(()) => {
                    log.push(format!("do:{}", step.name));
                    done.push(index);
                }
                Err(message) => {
                    log.push(format!("fail:{}", step.name));
                    let failure = Some((step.name.clone(), message));
                    for &i in done.iter().rev() {
                        let earlier = &mut self.steps[i];
                        (earlier.compensation)();
                        log.push(format!("undo:{}", earlier.name));
                    }
                    return SagaOutcome {
                        status: SagaStatus::Compensated,
                        log,
                        failure,
                    };
                }
            }
        }
        SagaOutcome {
            status: SagaStatus::Completed,
            log,
            failure: None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    #[test]
    fn all_steps_succeed() {
        let outcome = Saga::new()
            .step("a", || Ok(()), || {})
            .step("b", || Ok(()), || {})
            .run();
        assert_eq!(outcome.status, SagaStatus::Completed);
        assert_eq!(outcome.log, vec!["do:a", "do:b"]);
        assert_eq!(outcome.failure, None);
    }

    #[test]
    fn compensates_in_reverse_order_and_skips_failed_step() {
        let undone = RefCell::new(Vec::new());
        let outcome = Saga::new()
            .step("a", || Ok(()), || undone.borrow_mut().push("a"))
            .step("b", || Ok(()), || undone.borrow_mut().push("b"))
            .step("c", || Err("boom".into()), || undone.borrow_mut().push("c"))
            .step("d", || panic!("must not run"), || {})
            .run();
        assert_eq!(outcome.status, SagaStatus::Compensated);
        assert_eq!(
            outcome.log,
            vec!["do:a", "do:b", "fail:c", "undo:b", "undo:a"]
        );
        assert_eq!(outcome.failure, Some(("c".into(), "boom".into())));
        assert_eq!(*undone.borrow(), vec!["b", "a"]);
    }

    #[test]
    fn first_step_failing_compensates_nothing() {
        let outcome = Saga::new()
            .step("a", || Err("x".into()), || panic!("nothing to undo"))
            .run();
        assert_eq!(outcome.log, vec!["fail:a"]);
        assert_eq!(outcome.status.to_string(), "COMPENSATED");
    }

    #[test]
    fn empty_saga_completes() {
        let mut saga = Saga::new();
        assert!(saga.step_names().is_empty());
        assert_eq!(saga.run().status, SagaStatus::Completed);
    }

    #[test]
    fn steps_can_mutate_borrowed_state() {
        let balance = RefCell::new(100);
        let outcome = Saga::new()
            .step(
                "charge",
                || {
                    *balance.borrow_mut() -= 30;
                    Ok(())
                },
                || *balance.borrow_mut() += 30,
            )
            .step("ship", || Err("no courier".into()), || {})
            .run();
        assert_eq!(outcome.status, SagaStatus::Compensated);
        assert_eq!(*balance.borrow(), 100);
    }
}
