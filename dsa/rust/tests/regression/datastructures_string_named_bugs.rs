//! Named regressions for the string lesson.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::string::builder::StringBuilder;
use dsa::datastructures::string::{reverse_words, rle_decode, rle_encode};

#[test]
fn string_builder_insert_triggers_growth() {
    // Bug: only `append` checks the capacity, so inserting into a full
    // buffer leaves capacity < length.
    let mut sb = StringBuilder::new();
    sb.append("0123456789abcdef"); // exactly 16
    sb.insert(3, "xyz").unwrap();
    assert_eq!(sb.len(), 19);
    assert_eq!(sb.capacity(), 32);
}

#[test]
fn rle_encode_writes_count_one() {
    // Bug: skipping the count for single characters ("a3b") is ambiguous.
    assert_eq!(rle_encode("abbb").unwrap(), "1a3b");
}

#[test]
fn rle_decode_multi_digit_counts() {
    // Bug: reading one digit per count turns "12a" into "1a" + "2a"-ish garbage.
    assert_eq!(rle_decode("12a1b").unwrap(), "aaaaaaaaaaaab");
    assert_eq!(rle_encode(&"z".repeat(105)).unwrap(), "105z");
    assert_eq!(rle_decode("105z").unwrap().len(), 105);
}

#[test]
fn reverse_words_collapses_multiple_spaces() {
    // Bug: splitting on single spaces keeps empty words and doubles spaces.
    assert_eq!(reverse_words("  a   good   example "), "example good a");
}
