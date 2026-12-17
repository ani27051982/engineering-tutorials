//! # Chain of Responsibility
//!
//! An expense claim (in cents) walks a chain of approvers until one of them
//! approves it:
//!
//! * [`Approver`] is the handler trait. Each handler knows only its own
//!   successor and decides only for itself.
//! * [`TeamLead`], [`Manager`] and [`Director`] are the concrete handlers,
//!   with inclusive limits of 100000, 500000 and 2000000 cents.
//! * [`Approver::approve`] starts the walk at any handler and returns an
//!   [`ApprovalResult`]: who approved (or [`REJECTED`]) and every handler
//!   that looked at the claim.
//!
//! Rust note: a handler *owns* its successor (`Option<Box<dyn Approver>>`),
//! so a chain is built inside-out with [`TeamLead::with_next`], which takes
//! the successor by value and returns `self`. Ownership also makes a cycle
//! impossible to build, which in other languages is a classic way to get an
//! endless walk.
//!
//! Behaviour matches `designpatterns/fixtures/regression/chainofresponsibility.json`.
//!
//! ```
//! use designpatterns::behavioral::chainofresponsibility::{default_chain, Approver};
//! let result = default_chain().approve(250_000).unwrap();
//! assert_eq!(result.approved_by, "Manager");
//! assert_eq!(result.path, vec!["TeamLead", "Manager"]);
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// [`ApprovalResult::approved_by`] when nobody in the chain could approve.
pub const REJECTED: &str = "rejected";

/// Why a claim could not even enter the chain.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ApprovalError {
    /// The amount was below zero (zero is a valid claim).
    NegativeAmount(i64),
}

impl fmt::Display for ApprovalError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ApprovalError::NegativeAmount(a) => write!(f, "amount must not be negative: {a}"),
        }
    }
}

impl std::error::Error for ApprovalError {}

/// The outcome of one claim.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ApprovalResult {
    /// Name of the approving handler, or [`REJECTED`].
    pub approved_by: String,
    /// Every handler that looked at the claim, in order.
    pub path: Vec<String>,
}

impl ApprovalResult {
    /// Whether some handler approved the claim.
    pub fn approved(&self) -> bool {
        self.approved_by != REJECTED
    }
}

/// One handler in the chain.
///
/// A concrete handler supplies [`name`](Approver::name),
/// [`limit_cents`](Approver::limit_cents) and
/// [`successor`](Approver::successor); the walk itself is provided. Override
/// [`can_approve`](Approver::can_approve) to give one handler a different
/// rule without touching the others.
pub trait Approver {
    /// Identifies the handler in results.
    fn name(&self) -> &str;

    /// The highest amount this handler may approve.
    fn limit_cents(&self) -> i64;

    /// The next handler, or `None` at the end of the chain.
    fn successor(&self) -> Option<&dyn Approver>;

    /// Whether this handler approves `amount_cents` itself (inclusive limit).
    fn can_approve(&self, amount_cents: i64) -> bool {
        amount_cents <= self.limit_cents()
    }

    /// Starts the walk at this handler.
    ///
    /// # Errors
    /// [`ApprovalError::NegativeAmount`] for an amount below zero. It is
    /// checked once here, before any handler looks at the claim.
    fn approve(&self, amount_cents: i64) -> Result<ApprovalResult, ApprovalError> {
        if amount_cents < 0 {
            return Err(ApprovalError::NegativeAmount(amount_cents));
        }
        let mut path = Vec::new();
        Ok(self.handle(amount_cents, &mut path))
    }

    /// One step of the walk: record this handler, then approve or forward.
    /// [`approve`](Approver::approve) calls it; callers normally do not.
    fn handle(&self, amount_cents: i64, path: &mut Vec<String>) -> ApprovalResult {
        // Record before deciding, so a rejection still shows who looked.
        path.push(self.name().to_string());
        if self.can_approve(amount_cents) {
            return ApprovalResult {
                approved_by: self.name().to_string(),
                path: std::mem::take(path),
            };
        }
        match self.successor() {
            Some(next) => next.handle(amount_cents, path),
            None => ApprovalResult {
                approved_by: REJECTED.to_string(),
                path: std::mem::take(path),
            },
        }
    }
}

// The three concrete handlers differ only in name and limit, so one macro
// writes them; each is still its own type, as in the other languages.
macro_rules! concrete_approver {
    ($(#[$doc:meta])* $ty:ident, $limit:expr) => {
        $(#[$doc])*
        #[derive(Default)]
        pub struct $ty {
            next: Option<Box<dyn Approver>>,
        }

        impl $ty {
            /// The approval limit in cents (inclusive).
            pub const LIMIT_CENTS: i64 = $limit;

            /// A handler with no successor.
            pub fn new() -> Self {
                Self { next: None }
            }

            /// Takes `next` as the successor and returns `self`, so a chain
            /// is built inside-out: `a.with_next(b.with_next(c))`.
            pub fn with_next(mut self, next: impl Approver + 'static) -> Self {
                self.next = Some(Box::new(next));
                self
            }
        }

        impl Approver for $ty {
            fn name(&self) -> &str {
                stringify!($ty)
            }

            fn limit_cents(&self) -> i64 {
                Self::LIMIT_CENTS
            }

            fn successor(&self) -> Option<&dyn Approver> {
                self.next.as_deref()
            }
        }

        impl fmt::Debug for $ty {
            fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                f.debug_struct(stringify!($ty))
                    .field("next", &self.next.as_ref().map(|n| n.name().to_string()))
                    .finish()
            }
        }
    };
}

concrete_approver!(
    /// Approves claims up to 1,000.00 (100000 cents).
    TeamLead,
    100_000
);
concrete_approver!(
    /// Approves claims up to 5,000.00 (500000 cents).
    Manager,
    500_000
);
concrete_approver!(
    /// Approves claims up to 20,000.00 (2000000 cents).
    Director,
    2_000_000
);

/// `TeamLead -> Manager -> Director`; returns the head.
pub fn default_chain() -> Box<dyn Approver> {
    Box::new(TeamLead::new().with_next(Manager::new().with_next(Director::new())))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn names(head: &dyn Approver) -> Vec<String> {
        let mut out = Vec::new();
        let mut h = Some(head);
        while let Some(handler) = h {
            out.push(handler.name().to_string());
            h = handler.successor();
        }
        out
    }

    #[test]
    fn default_chain_is_lead_manager_director() {
        let chain = default_chain();
        assert_eq!(names(chain.as_ref()), ["TeamLead", "Manager", "Director"]);
        assert!(chain
            .successor()
            .unwrap()
            .successor()
            .unwrap()
            .successor()
            .is_none());
    }

    #[test]
    fn each_level_approves_up_to_and_including_its_limit() {
        let chain = default_chain();
        let who = |a| chain.approve(a).unwrap().approved_by;
        assert_eq!(who(0), "TeamLead");
        assert_eq!(who(100_000), "TeamLead");
        assert_eq!(who(100_001), "Manager");
        assert_eq!(who(500_000), "Manager");
        assert_eq!(who(500_001), "Director");
        assert_eq!(who(2_000_000), "Director");
    }

    #[test]
    fn over_every_limit_is_rejected_with_full_path() {
        let r = default_chain().approve(2_000_001).unwrap();
        assert_eq!(r.approved_by, REJECTED);
        assert!(!r.approved());
        assert_eq!(r.path, ["TeamLead", "Manager", "Director"]);
    }

    #[test]
    fn negative_amount_is_an_error() {
        assert_eq!(
            default_chain().approve(-1).unwrap_err(),
            ApprovalError::NegativeAmount(-1)
        );
        assert_eq!(
            ApprovalError::NegativeAmount(-5).to_string(),
            "amount must not be negative: -5"
        );
    }

    #[test]
    fn approve_can_start_in_the_middle_of_the_chain() {
        let manager = Manager::new().with_next(Director::new());
        let r = manager.approve(50).unwrap();
        assert_eq!(r.approved_by, "Manager");
        assert_eq!(r.path, ["Manager"]);
    }

    #[test]
    fn a_handler_alone_rejects_what_it_cannot_approve() {
        let r = TeamLead::new().approve(100_001).unwrap();
        assert_eq!(r.approved_by, REJECTED);
        assert_eq!(r.path, ["TeamLead"]);
    }

    #[test]
    fn overriding_can_approve_changes_one_handler_only() {
        // A handler on leave never approves and always passes the claim on.
        struct OnLeave {
            next: Director,
        }
        impl Approver for OnLeave {
            fn name(&self) -> &str {
                "OnLeave"
            }
            fn limit_cents(&self) -> i64 {
                500_000
            }
            fn successor(&self) -> Option<&dyn Approver> {
                Some(&self.next)
            }
            fn can_approve(&self, _: i64) -> bool {
                false
            }
        }
        let chain = TeamLead::new().with_next(OnLeave {
            next: Director::new(),
        });
        let r = chain.approve(200_000).unwrap();
        assert_eq!(r.approved_by, "Director");
        assert_eq!(r.path, ["TeamLead", "OnLeave", "Director"]);
    }

    #[test]
    fn debug_shows_the_successor_name() {
        let lead = TeamLead::new().with_next(Manager::new());
        assert_eq!(format!("{lead:?}"), "TeamLead { next: Some(\"Manager\") }");
    }
}
