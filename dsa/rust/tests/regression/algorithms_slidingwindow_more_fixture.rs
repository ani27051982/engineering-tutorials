//! `algorithms/slidingwindow.json`: maximum sum of a size-k window,
//! longest substring without repeats (substring and length) and minimum
//! window substring. `"error"` means the call must return `Err`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{field, int, ints, list, load, result, text};
use dsa::algorithms::slidingwindow::longestsubstringwithoutrepeats::longest_substring_without_repeats;
use dsa::algorithms::slidingwindow::maxsumsubarray::max_sum_subarray;
use dsa::algorithms::slidingwindow::minimumwindowsubstring::minimum_window_substring;

#[test]
fn max_sum_subarray_fixture() {
    let fixture = load("algorithms/slidingwindow.json");
    let cases = list(&fixture, "max_sum_subarray");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let array = ints(field(case, "array"));
        let k = usize::try_from(int(field(case, "k"))).expect("fixture k >= 0");
        let got = max_sum_subarray(&array, k).map(|sum| i64::try_from(sum).expect("fits"));
        assert_eq!(
            &result(got),
            field(case, "expected"),
            "max_sum_subarray/{name}"
        );
    }
}

#[test]
fn longest_substring_without_repeats_fixture() {
    let fixture = load("algorithms/slidingwindow.json");
    let cases = list(&fixture, "longest_substring_without_repeats");
    assert!(!cases.is_empty());
    for case in cases {
        let input = text(field(case, "text"));
        let got = longest_substring_without_repeats(input);
        assert_eq!(got, text(field(case, "substring")), "{input:?}");
        assert_eq!(got.len() as i64, int(field(case, "length")), "{input:?}");
    }
}

#[test]
fn minimum_window_substring_fixture() {
    let fixture = load("algorithms/slidingwindow.json");
    let cases = list(&fixture, "minimum_window_substring");
    assert!(!cases.is_empty());
    for case in cases {
        let (s, t) = (text(field(case, "s")), text(field(case, "t")));
        assert_eq!(
            minimum_window_substring(s, t),
            text(field(case, "expected")),
            "minimum_window_substring({s:?}, {t:?})"
        );
    }
}
