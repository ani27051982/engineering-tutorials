//! Runnable demo of the Interpreter lesson: pricing rules are parsed into an
//! `Expression` tree and evaluated against a context of variables.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_interpreter
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::collections::HashMap;

use designpatterns::behavioral::interpreter::{evaluate, parse, tokenize, Expression};

/// Tokenizes and parses a rule, prints its fully bracketed form, evaluates it
/// in two contexts, builds a tree by hand, and shows each error kind.
fn main() {
    println!("== Interpreter (pricing rules) ==");

    let source = "price * qty - qty / 10 * price";
    println!(
        "tokenize({source:?}) -> {:?} tokens",
        tokenize(source).map(|t| t.len())
    );
    let rule = match parse(source) {
        Ok(r) => r,
        Err(e) => {
            println!("parse -> error: {e}");
            return;
        }
    };
    // Display shows how precedence was resolved.
    println!("parse(..).to_string() -> {rule}");

    for qty in [25, 9] {
        let ctx = HashMap::from([("price".to_string(), 1000), ("qty".to_string(), qty)]);
        println!(
            "evaluate with price 1000, qty {qty} -> {:?}",
            rule.evaluate(&ctx)
        );
    }

    // The same tree can be built in code; parse is just a convenient front end.
    let by_hand = Expression::Negate(Box::new(Expression::Add(
        Box::new(Expression::Number(2)),
        Box::new(Expression::Variable("x".to_string())),
    )));
    let ctx = HashMap::from([("x".to_string(), 5)]);
    println!("{by_hand} with x=5 -> {:?}", by_hand.evaluate(&ctx));

    // Edge case: parentheses and unary minus.
    println!(
        "evaluate(\"-(3 - 10) * 2\") -> {:?}",
        evaluate("-(3 - 10) * 2", &HashMap::new())
    );

    // Error paths: syntax, unknown variable, division by zero, overflow.
    let empty = HashMap::new();
    for bad in [
        "2 + * 3",
        "total + 1",
        "10 / (5 - 5)",
        "9007199254740991 * 9007199254740991",
    ] {
        match evaluate(bad, &empty) {
            Ok(v) => println!("evaluate({bad:?}) -> unexpected {v}"),
            Err(e) => println!("evaluate({bad:?}) -> error: {e}"),
        }
    }
}
