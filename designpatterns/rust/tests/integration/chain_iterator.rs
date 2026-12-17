//! Chain of Responsibility walked with the Iterator lesson's iterators.
//!
//! The chain's handlers, collected by following `successor()`, become a plain
//! list. A `ForwardIterator` over that list replays the path the chain
//! walked, and a `FilterIterator` that keeps "handlers that can approve"
//! must yield first the very handler the chain picks.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::chainofresponsibility::{default_chain, Approver, REJECTED};
use designpatterns::behavioral::iterator::{
    collect, FilterIterator, ForwardIterator, ItemIterator,
};

/// One handler's name and limit, copied out of the chain. (The iterators own
/// their items, and the chain owns its handlers, so we copy what we need.)
#[derive(Debug, Clone, PartialEq)]
struct Level {
    name: String,
    limit: i64,
}

fn levels(head: &dyn Approver) -> Vec<Level> {
    let mut out = Vec::new();
    let mut h = Some(head);
    while let Some(handler) = h {
        out.push(Level {
            name: handler.name().to_string(),
            limit: handler.limit_cents(),
        });
        h = handler.successor();
    }
    out
}

#[test]
fn filter_iterator_finds_the_same_approver_as_the_chain() {
    let chain = default_chain();
    let all = levels(chain.as_ref());
    for amount in [
        0, 99_999, 100_000, 100_001, 500_000, 1_999_999, 2_000_000, 2_000_001,
    ] {
        let picked = chain.approve(amount).unwrap().approved_by;
        let mut able = FilterIterator::new(ForwardIterator::new(&all), move |l: &Level| {
            amount <= l.limit
        });
        let first = if able.has_next() {
            able.next_item().unwrap().name
        } else {
            REJECTED.to_string()
        };
        assert_eq!(first, picked, "amount {amount}");
    }
}

#[test]
fn forward_iterator_reproduces_the_path_the_chain_walked() {
    let chain = default_chain();
    let all = levels(chain.as_ref());
    for amount in [50, 300_000, 1_500_000, 9_999_999] {
        let result = chain.approve(amount).unwrap();
        // Walk levels until (and including) the first that covers the amount.
        let mut it = ForwardIterator::new(&all);
        let mut path = Vec::new();
        while it.has_next() {
            let level = it.next_item().unwrap();
            path.push(level.name.clone());
            if amount <= level.limit {
                break;
            }
        }
        assert_eq!(path, result.path, "amount {amount}");
    }
}

#[test]
fn audit_report_lists_who_may_sign_each_claim() {
    // A month of claims: for each, every level allowed to sign it.
    let chain = default_chain();
    let all = levels(chain.as_ref());
    let claims = [80_000, 450_000, 2_500_000];
    let report: Vec<Vec<String>> = claims
        .iter()
        .map(|&amount| {
            let mut it = FilterIterator::new(ForwardIterator::new(&all), move |l: &Level| {
                amount <= l.limit
            });
            collect(&mut it).into_iter().map(|l| l.name).collect()
        })
        .collect();
    assert_eq!(
        report,
        vec![
            vec!["TeamLead", "Manager", "Director"],
            vec!["Manager", "Director"],
            vec![],
        ]
    );
}
