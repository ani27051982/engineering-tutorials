//! `datastructures/string.json`: key `builder` (operation scripts for
//! `StringBuilder`) and one function-style key per string function.
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::{function_cases, run_keyed_scripts, str_arg};
use crate::support::{done, error, field, index_arg, list, result, text};
use dsa::datastructures::string::builder::StringBuilder;
use dsa::datastructures::string::{
    is_anagram, longest_common_prefix, reverse_words, rle_decode, rle_encode,
};
use serde_json::Value;

#[test]
fn string_builder_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/string.json",
        "builder",
        |_| StringBuilder::new(),
        |sb, op, args| match op {
            "append" => {
                sb.append(str_arg(args, 1));
                done()
            }
            "insert" => index_arg(args, 1).map_or_else(error, |i| {
                result(sb.insert(i, str_arg(args, 2)).map(|()| done()))
            }),
            "delete" => match (index_arg(args, 1), index_arg(args, 2)) {
                (Some(start), Some(end)) => result(sb.delete(start, end).map(|()| done())),
                _ => error(),
            },
            "char_at" => {
                index_arg(args, 1).map_or_else(error, |i| result(sb.char_at(i).map(String::from)))
            }
            "reverse" => {
                sb.reverse();
                done()
            }
            "clear" => {
                sb.clear();
                done()
            }
            "length" => sb.len().into(),
            "capacity" => sb.capacity().into(),
            "to_string" => sb.to_string().into(),
            other => panic!("unknown string builder operation {other}"),
        },
    );
    assert_eq!(cases, 6);
}

/// Runs every case of a single-string function key.
fn check_unary(key: &str, function: impl Fn(&str) -> Value) {
    for case in function_cases("datastructures/string.json", key) {
        let input = text(field(&case, "s"));
        assert_eq!(
            &function(input),
            field(&case, "expected"),
            "{key}({input:?})"
        );
    }
}

#[test]
fn reverse_words_fixture() {
    check_unary("reverse_words", |s| reverse_words(s).into());
}

#[test]
fn rle_encode_fixture() {
    check_unary("rle_encode", |s| result(rle_encode(s)));
}

#[test]
fn rle_decode_fixture() {
    check_unary("rle_decode", |s| result(rle_decode(s)));
}

#[test]
fn is_anagram_fixture() {
    for case in function_cases("datastructures/string.json", "is_anagram") {
        let (a, b) = (text(field(&case, "a")), text(field(&case, "b")));
        assert_eq!(
            &Value::from(is_anagram(a, b)),
            field(&case, "expected"),
            "is_anagram({a:?}, {b:?})"
        );
    }
}

#[test]
fn longest_common_prefix_fixture() {
    for case in function_cases("datastructures/string.json", "longest_common_prefix") {
        let strings: Vec<&str> = list(&case, "strings").iter().map(text).collect();
        assert_eq!(
            &Value::from(longest_common_prefix(&strings)),
            field(&case, "expected"),
            "longest_common_prefix({strings:?})"
        );
    }
}
