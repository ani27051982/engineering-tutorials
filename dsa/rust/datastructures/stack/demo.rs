//! # Stack demo
//!
//! A runnable tour of [`Stack`]: push, peek and pop in last-in first-out
//! order, a classic use (checking balanced brackets), and popping an empty
//! stack, which returns an error instead of panicking.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example stack
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::stack::Stack;

/// `true` when every bracket in `text` is closed in the right order: each
/// opener is pushed, and each closer must match the most recent opener.
fn balanced(text: &str) -> bool {
    let mut open = Stack::new();
    for c in text.chars() {
        match c {
            '(' | '[' | '{' => open.push(c),
            ')' | ']' | '}' => {
                let expected = match c {
                    ')' => '(',
                    ']' => '[',
                    _ => '{',
                };
                if open.pop() != Ok(expected) {
                    return false;
                }
            }
            _ => {}
        }
    }
    open.is_empty()
}

/// Pushes, peeks and pops a few values and prints one line per step.
fn main() {
    println!("== Stack ==");
    let mut s = Stack::new();
    for x in [1, 2, 3] {
        s.push(x);
    }
    println!("push 1, 2, 3 -> len {}", s.len());
    println!("peek -> {:?} (the last value pushed)", s.peek());
    println!("pop -> {:?}", s.pop());
    println!("pop -> {:?}", s.pop());
    println!("len -> {}, is_empty -> {}", s.len(), s.is_empty());
    println!("pop -> {:?}", s.pop());

    // Error path: an empty stack reports Empty instead of panicking.
    match s.pop() {
        Ok(v) => println!("pop on empty -> {v}"),
        Err(e) => println!("pop on empty -> error: {e}"),
    }
    match s.peek() {
        Ok(v) => println!("peek on empty -> {v}"),
        Err(e) => println!("peek on empty -> error: {e}"),
    }

    // A typical use: the most recent unmatched opener is on top.
    for text in ["{[()()]}", "([)]", "((", ""] {
        println!("balanced({text:?}) -> {}", balanced(text));
    }
}
