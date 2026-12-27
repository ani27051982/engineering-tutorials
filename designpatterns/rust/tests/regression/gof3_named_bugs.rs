//! Named regressions for Template Method, Visitor and Interpreter: each test
//! name says which bug it guards against.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::HashMap;

use designpatterns::behavioral::interpreter::{evaluate, parse, InterpreterError};
use designpatterns::behavioral::templatemethod::{CsvExporter, DataExporter, ExportError};
use designpatterns::behavioral::visitor::{Food, ShoppingCart, TaxVisitor};

/// Bug: wrapping a CSV value in quotes without doubling the inner ones ends
/// the field early.
#[test]
fn csv_quote_inside_a_value_must_be_doubled() {
    let out = CsvExporter::new(&["q"], false)
        .unwrap()
        .export(&[vec!["5\" disk".to_string()]])
        .unwrap();
    assert_eq!(out.lines, ["\"5\"\" disk\""]);
}

/// Records every step the template calls on it.
struct SpyExporter {
    columns: Vec<String>,
    calls: RefCell<Vec<&'static str>>,
}

impl DataExporter for SpyExporter {
    fn columns(&self) -> &[String] {
        &self.columns
    }
    fn header_lines(&self, _: &[String]) -> Vec<String> {
        self.calls.borrow_mut().push("header");
        vec!["h".into()]
    }
    fn format_row(&self, row: &[String]) -> String {
        self.calls.borrow_mut().push("row");
        row.join(",")
    }
}

/// Bug: validating inside the row loop wrote the header and the first rows,
/// then failed on the bad row.
#[test]
fn row_width_mismatch_must_fail_before_open() {
    let spy = SpyExporter {
        columns: vec!["a".into(), "b".into()],
        calls: RefCell::new(Vec::new()),
    };
    let rows = vec![vec!["1".into(), "2".into()], vec!["3".to_string()]];
    assert!(matches!(
        spy.export(&rows),
        Err(ExportError::RowWidth { row: 2, .. })
    ));
    assert!(spy.calls.borrow().is_empty());
}

/// Bug: summing exact taxes and rounding once gave 1 cent for two 10-cent
/// food items instead of 1 + 1 = 2.
#[test]
fn tax_is_rounded_per_item_not_on_the_total() {
    let mut cart = ShoppingCart::new();
    cart.add(Box::new(Food::new("Gum", 10, 5).unwrap()))
        .add(Box::new(Food::new("Mint", 10, 5).unwrap()));
    let mut tax = TaxVisitor::default();
    cart.accept(&mut tax);
    assert_eq!(tax.total_cents(), 2);
}

/// Bug: right recursion (`term ("-" expression)?`) made 10 - 3 - 2 equal 9.
#[test]
fn subtraction_is_left_associative() {
    assert_eq!(parse("10 - 3 - 2").unwrap().to_string(), "((10 - 3) - 2)");
    assert_eq!(evaluate("10 - 3 - 2", &HashMap::new()), Ok(5));
    assert_eq!(evaluate("64 / 4 / 2", &HashMap::new()), Ok(8));
}

/// Bug: a floor division (as Python's `//` or `div_euclid`) gave -4 for
/// -7 / 2; every language of the lesson truncates toward zero.
#[test]
fn division_truncates_toward_zero_not_floor() {
    assert_eq!(evaluate("-7 / 2", &HashMap::new()), Ok(-3));
    assert_eq!(evaluate("7 / -2", &HashMap::new()), Ok(-3));
}

/// Parser, tree and even dropping the tree recurse: 100,000 `(` overflowed the
/// stack, which aborts the whole process and cannot be caught.
#[test]
fn huge_input_is_a_syntax_error_not_an_abort() {
    for source in [
        "(".repeat(100_000) + "1" + &")".repeat(100_000),
        "-".repeat(100_000) + "1",
        "1".to_string() + &"+1".repeat(100_000),
    ] {
        assert!(matches!(
            evaluate(&source, &HashMap::new()),
            Err(InterpreterError::Syntax(_))
        ));
    }
}

#[test]
fn nesting_and_token_limits_are_inclusive() {
    let eval = |source: String| evaluate(&source, &HashMap::new());
    assert_eq!(eval("(".repeat(100) + "1" + &")".repeat(100)), Ok(1));
    assert_eq!(eval("-".repeat(100) + "1"), Ok(1));
    assert_eq!(eval("1".to_string() + &"+1".repeat(499)), Ok(500)); // 999 tokens
    assert_eq!(eval("(1)".to_string() + &"+(1)".repeat(149)), Ok(150)); // closed groups do not add up
    assert_eq!(eval("0".repeat(20) + "1"), Ok(1)); // leading zeros do not count
    for source in [
        "(".repeat(101) + "1" + &")".repeat(101),
        "-".repeat(50) + &"(".repeat(51) + "1" + &")".repeat(51),
        "1".to_string() + &"+1".repeat(500), // 1001 tokens
    ] {
        assert!(matches!(parse(&source), Err(InterpreterError::Syntax(_))));
    }
}
