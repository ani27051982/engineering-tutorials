//! Unit-test helpers shared by every sorting module (compiled only for
//! `cargo test`). A new sort can call [`check_sorts_i64`] from its own
//! `#[cfg(test)] mod tests` to get the standard edge cases for free.
//!
//! Author: Animesh Kumar Dubey

/// Inputs that break sorts in different ways: empty, single, already
/// sorted, reversed, duplicates, negatives, all equal.
pub(crate) const EDGE_CASES: [&[i64]; 7] = [
    &[],
    &[7],
    &[1, 2, 3, 4, 5],
    &[5, 4, 3, 2, 1],
    &[3, 1, 3, 2, 1, 3],
    &[0, -5, 12, -1, 7, -5],
    &[4, 4, 4, 4],
];

/// Asserts that `sort` sorts every edge case like `slice::sort` does and
/// leaves its input untouched. `name` appears in failure messages.
pub(crate) fn check_sorts_i64(name: &str, sort: impl Fn(&[i64]) -> Vec<i64>) {
    for input in EDGE_CASES {
        let snapshot = input.to_vec();
        let mut expected = input.to_vec();
        expected.sort();
        assert_eq!(sort(input), expected, "{name} on {input:?}");
        assert_eq!(input, snapshot.as_slice(), "{name} mutated its input");
    }
}

/// A key with a tag that the comparison ignores, for stability tests.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct Tagged(pub i32, pub char);

impl PartialOrd for Tagged {
    fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
        Some(self.cmp(other))
    }
}

impl Ord for Tagged {
    fn cmp(&self, other: &Self) -> std::cmp::Ordering {
        self.0.cmp(&other.0)
    }
}

/// Input and expected output for a stability check: equal keys must keep
/// their original order.
pub(crate) fn stability_case() -> (Vec<Tagged>, Vec<Tagged>) {
    let input = vec![
        Tagged(2, 'a'),
        Tagged(1, 'b'),
        Tagged(2, 'c'),
        Tagged(1, 'd'),
    ];
    let expected = vec![
        Tagged(1, 'b'),
        Tagged(1, 'd'),
        Tagged(2, 'a'),
        Tagged(2, 'c'),
    ];
    (input, expected)
}
