# Interpreter

**Represent each rule of a small language as a class, and evaluate a sentence
by evaluating its tree of objects.** Integer arithmetic with variables:
`price * qty - qty / 10 * price`.

Results match `fixtures/regression/interpreter.json`.

## How it works

```text
"(a + 1) * b"  --tokenize-->  ( a + 1 ) * b  --Parser-->  Multiply(Add(Variable a, Number 1), Variable b)
                                                          .evaluate({"a": 2, "b": 5}) == 15
                                                          .to_string() == "((a + 1) * b)"
```

Grammar (recursive descent, one parser method per rule):

```text
expression := term (("+" | "-") term)*      left associative
term       := unary (("*" | "/") unary)*    left associative
unary      := "-" unary | primary           binds tightest
primary    := NUMBER | IDENTIFIER | "(" expression ")"
```

- Tokens: ASCII digits (at most 2^53 − 1), identifiers `[A-Za-z_][A-Za-z0-9_]*`,
  `+ - * / ( )`; whitespace is skipped; anything else is a syntax error.
- Limits: at most 1000 tokens (`MAX_TOKENS`) and 100 nested levels of parentheses
  and unary minus (`MAX_NESTING`); more is a syntax error. Parser and tree both
  recurse, so without limits a caller could send 300 `(` and get a
  `RecursionError`. The largest rule needs about 550 of Python's 1000 stack
  frames to evaluate or print; `repr()` of it needs twice as many and fails, so
  log `str(tree)`.
- Nodes: `Number`, `Variable`, `Negate`, `Add`, `Subtract`, `Multiply`, `Divide`.
- Both operands are always evaluated, left first.
- `Divide` truncates toward zero: `-7 / 2 == -3` (Python's `//` would give `-4`).
- `to_string` is canonical and fully parenthesised; parsing it again gives an
  equal tree (as long as it stays within the limits: it has one pair of
  parentheses per operator).

## When to use

- A small, stable language that users or configuration write: pricing rules,
  filters, feature-flag conditions, spreadsheet-like formulas.
- The same sentence is evaluated many times against different data, so parse
  once and keep the tree.

## Trade-offs

- Pro: each rule is a small class; adding an operator is a node class and a
  parser line.
- Pro: the tree is data, so it can be printed, compared, simplified or checked
  before it ever runs (a bad rule fails when it is loaded).
- Con: one class per rule does not scale to big grammars; use a parser
  generator there.
- Con: walking a tree of objects is slower than compiled code.
- Never use `eval()` for user formulas: it runs arbitrary Python.

## API

| Member | Meaning |
|---|---|
| `tokenize(source) -> list[Token]` | `Token(kind, text)`, kinds `NUMBER`, `IDENTIFIER`, `OPERATOR` |
| `parse(source) -> Expression` | `ExpressionSyntaxError` for malformed input |
| `Parser(source).parse()` | the same, as a class |
| `Expression.evaluate(context)` | `UnknownVariableError`, `DivisionByZeroError` |
| `Expression.to_string()` / `str(e)` | canonical text |
| `Number`, `Variable`, `Negate`, `Add`, `Subtract`, `Multiply`, `Divide` | frozen dataclasses; equal trees compare equal |
| `evaluate(source, context=None)` | parse and evaluate in one call |
| `ExpressionError` | base of the three error types (a `ValueError`) |

## Usage

```python
from behavioral.interpreter import parse

rule = parse("price * qty - qty / 10 * price")   # every tenth item free
assert rule.evaluate({"price": 1000, "qty": 25}) == 23000
assert rule.to_string() == "((price * qty) - ((qty / 10) * price))"
```

## Common mistakes

- Right recursion (`term ("-" expression)?`) makes `10 - 3 - 2` equal 9; use
  a loop for left-associative operators.
- Using `//` for the division and getting floor instead of truncation.
- Giving unary minus a lower precedence than `*` without meaning to.
- Accepting leftover tokens: `1 2` must be an error, not `1`.

## How to run

The `main()` at the end of [expression.py](expression.py) is a runnable demo
(parse expressions into trees once, evaluate them against contexts, and the
error kinds); run it from the language folder:

```bash
cd designpatterns/python
python3 -m behavioral.interpreter.expression
```
