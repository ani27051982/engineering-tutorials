//! Runnable demo of the Chain of Responsibility lesson: an expense claim
//! is passed along TeamLead -> Manager -> Director until one can approve it.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_chainofresponsibility
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::chainofresponsibility::{
    default_chain, Approver, Director, Manager, TeamLead,
};

/// Sends claims of several sizes through the default chain, builds a shorter
/// chain by hand, and shows the error for a negative amount.
fn main() {
    println!("== Chain of Responsibility (approvals) ==");

    let chain = default_chain();
    println!(
        "limits (cents) -> TeamLead {}, Manager {}, Director {}",
        TeamLead::LIMIT_CENTS,
        Manager::LIMIT_CENTS,
        Director::LIMIT_CENTS
    );
    // 100_000 is exactly the team lead's limit: limits are inclusive.
    for amount in [50_000, 100_000, 250_000, 1_500_000, 3_000_000] {
        match chain.approve(amount) {
            Ok(r) => println!(
                "approve({amount}) -> approved_by {:?}, approved {}, path {:?}",
                r.approved_by,
                r.approved(),
                r.path
            ),
            Err(e) => println!("approve({amount}) -> error: {e}"),
        }
    }

    // Chains are built inside-out because each handler owns the next one.
    let short = TeamLead::new().with_next(Manager::new());
    match short.approve(1_500_000) {
        Ok(r) => println!(
            "TeamLead -> Manager only: approve(1500000) -> approved_by {:?}, path {:?}",
            r.approved_by, r.path
        ),
        Err(e) => println!("short chain -> error: {e}"),
    }

    // Edge case: a zero claim is approved by the first handler.
    if let Ok(r) = chain.approve(0) {
        println!("approve(0) -> approved_by {:?}", r.approved_by);
    }
    // Error path: invalid input is rejected before any handler sees it.
    match chain.approve(-5) {
        Ok(r) => println!("approve(-5) -> unexpected {:?}", r.approved_by),
        Err(e) => println!("approve(-5) -> error: {e}"),
    }
}
