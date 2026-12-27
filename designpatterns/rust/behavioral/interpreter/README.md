# Interpreter (Rust)

**Concept.** Represent each rule of a small language as part of a tree and
evaluate a sentence by evaluating its tree. Integer arithmetic with
variables: `price * qty - qty / 10 * price`.

Results match `fixtures/regression/interpreter.json`.

## How it works

```text
"(a + 1) * b"  --tokenize-->  ( a + 1 ) * b  --parse-->  Multiply(Add(Variable("a"), Number(1)), Variable("b"))
                                                         .evaluate(&{"a": 2, "b": 5}) == Ok(15)
                                                         .to_string() == "((a + 1) * b)"
```

Grammar (recursive descent, one parser method per rule):

```text
expression := term (("+" | "-") term)*      left associative
term       := unary (("*" | "/") unary)*    left associative
unary      := "-" unary | primary           binds tightest
primary    := NUMBER | IDENTIFIER | "(" expression ")"
```

* Tokens: ASCII digits (at most 2^53 − 1), identifiers `[A-Za-z_][A-Za-z0-9_]*`,
  `+ - * / ( )`; whitespace is skipped; anything else is `Syntax`.
* Limits: at most 1000 tokens (`MAX_TOKENS`) and 100 nested levels of parentheses
  and unary minus (`MAX_NESTING`); more is `Syntax`. Parser and tree both recurse:
  without limits a caller could send 100,000 `(` and overflow the stack, which
  aborts the whole process.
* `enum Expression` has one variant per rule: `Number`, `Variable`, `Negate`,
  `Add`, `Subtract`, `Multiply`, `Divide`.
* Both operands are always evaluated, left first.
* `Divide` truncates toward zero (`-7 / 2 == -3`), Rust's own `/`.
* Arithmetic outside `i64` is `InterpreterError::Overflow` (checked
  arithmetic), never a panic or a silent wrap.
* `Display` is canonical and fully parenthesised; parsing it again gives an
  equal tree (as long as it stays within the limits: it has one pair of
  parentheses per operator).

## When to use

* A small, stable language that users or configuration write: pricing rules,
  filters, feature-flag conditions, spreadsheet-like formulas.
* The same sentence is evaluated many times against different data, so parse
  once and keep the tree.

## Trade-offs

* Pro: each rule is one variant and one `match` arm; adding an operator is a
  variant, an arm and a parser line, and the compiler finds every `match` to
  update.
* Pro: the tree is data, so it can be printed, compared or checked before it
  runs (the integration tests reject a pricing rule that uses an unknown
  variable when it is loaded).
* Con: hand-written parsers do not scale to big grammars; use a parser
  generator there.
* Rust: the classic pattern has one class per rule; a closed `enum` is the
  idiomatic form and loses nothing for a fixed grammar.

## API

| Item | Meaning |
|---|---|
| `tokenize(source)? -> Vec<Token>` | `Token::{Number(i64), Identifier(String), Operator(char)}` |
| `parse(source)? -> Expression` | `InterpreterError::Syntax` for malformed input |
| `Expression::evaluate(&HashMap<String, i64>)? -> i64` | `UnknownVariable`, `DivisionByZero`, `Overflow` |
| `expression.to_string()` (`Display`) | canonical text |
| `evaluate(source, &context)?` | parse and evaluate in one call |
| `MAX_LITERAL`, `MAX_TOKENS`, `MAX_NESTING` | 2^53 − 1, 1000, 100 |

## Usage

```rust
use std::collections::HashMap;
use designpatterns::behavioral::interpreter::parse;

let rule = parse("price * qty - qty / 10 * price").unwrap(); // every tenth item free
let ctx = HashMap::from([("price".to_string(), 1000), ("qty".to_string(), 25)]);
assert_eq!(rule.evaluate(&ctx), Ok(23000));
assert_eq!(rule.to_string(), "((price * qty) - ((qty / 10) * price))");
```

## Common mistakes

* Right recursion (`term ("-" expression)?`) makes `10 - 3 - 2` equal 9; use a
  loop for left-associative operators.
* Using `div_euclid` (or porting Python's `//`) and getting `-4` for `-7 / 2`.
* Plain `+`/`*` on `i64`: debug builds panic on overflow, release builds wrap.
* Accepting leftover tokens: `1 2` must be an error, not `1`.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_interpreter
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
