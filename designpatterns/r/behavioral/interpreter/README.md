# Interpreter (R)

**What it is.** Each rule of a small language is a class, and a sentence is
evaluated by evaluating its tree of objects. Integer arithmetic with
variables: `price * qty - qty / 10 * price`.

Results match `fixtures/regression/interpreter.json`.

## How it works

```text
"(a + 1) * b"  --tokenize-->  ( a + 1 ) * b  --parse_expression-->  Multiply(Add(Variable a, Number 1), Variable b)
                                                                    $evaluate(list(a = 2, b = 5)) == 15
                                                                    $to_string() == "((a + 1) * b)"
```

Grammar (recursive descent, one local function per rule):

```text
expression := term (("+" | "-") term)*      left associative
term       := unary (("*" | "/") unary)*    left associative
unary      := "-" unary | primary           binds tightest
primary    := NUMBER | IDENTIFIER | "(" expression ")"
```

* Tokens: ASCII digits (at most 2^53 − 1), identifiers `[A-Za-z_][A-Za-z0-9_]*`,
  `+ - * / ( )`; whitespace is skipped; anything else is a syntax error.
* Limits: at most 1000 tokens (`MAX_TOKENS`) and 100 nested levels of parentheses
  and unary minus (`MAX_NESTING`); more is a syntax error. Parser and tree both
  recurse, so without limits a caller could send 5000 `(` and end in a
  stack overflow error.
* Nodes (R6): `Number`, `Variable`, `Negate`, and `Add`, `Subtract`,
  `Multiply`, `Divide` (sharing `BinaryExpression`), all inheriting `Expression`.
* Both operands are always evaluated, left first.
* `Divide` truncates toward zero: `-7 / 2` is `-3`, not `-7 %/% 2 == -4`.
* Values are doubles holding whole numbers. A result beyond ±(2^53 − 1) would
  silently lose digits, so it signals `expression_overflow_error`.
* `to_string()` is canonical and fully parenthesised; parsing it again gives
  the same tree (as long as it stays within the limits: it has one pair of
  parentheses per operator).

## When to use it

* A small, stable language that users or configuration write: pricing rules,
  filters, feature-flag conditions, spreadsheet-like formulas.
* The same sentence is evaluated many times against different data, so parse
  once and keep the tree.

## Trade-offs

| Pros | Cons |
|---|---|
| Each rule is a small class; a new operator is a class and a parser line | One class per rule does not scale to big grammars |
| The tree is data: print, compare or check it before running it | Walking R6 objects is slow compared with vectorised R |
| No `eval(parse(text = ...))`, which would run arbitrary R code | |

## Public API

| Member | Meaning |
|---|---|
| `tokenize(source)` | list of `list(kind, text)`, kinds `"number"`, `"identifier"`, `"operator"` |
| `parse_expression(source)` | an `Expression`; `expression_syntax_error` for malformed input (named so because `parse` is base R) |
| `expr$evaluate(context)` | `context` is a named list or vector; `unknown_variable_error`, `division_by_zero_error`, `expression_overflow_error` |
| `expr$to_string()` | canonical text |
| `Number`, `Variable`, `Negate`, `Add`, `Subtract`, `Multiply`, `Divide` | node classes (`$new(...)`) |
| `evaluate_source(source, context)` | parse and evaluate in one call |
| `MAX_LITERAL`, `MAX_TOKENS`, `MAX_NESTING` | 2^53 − 1, 1000, 100 |

Every condition also carries the class `expression_error`.

## Usage

```r
source("load_all.R")
rule <- parse_expression("price * qty - qty / 10 * price") # every tenth item free
rule$evaluate(list(price = 1000, qty = 25))                 # 23000
rule$to_string()                                            # "((price * qty) - ((qty / 10) * price))"
```

## Common mistakes

* Right recursion (`term ("-" expression)?`) makes `10 - 3 - 2` equal 9; use a
  loop for left-associative operators.
* Using `%/%` for the division and getting floor instead of truncation.
* `eval(parse(text = rule))` for user formulas: it runs any R code.
* Accepting leftover tokens: `1 2` must be an error, not `1`.

## How to run

`interpreter.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/interpreter/interpreter.R
```
