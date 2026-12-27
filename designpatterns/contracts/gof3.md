# Contract: `gof3` (Template Method, Visitor, Interpreter)

Reference implementation: `tools/reference/designpatterns_gof3.py`, merged into the fixtures by
`tools/generate_fixtures.py` → `build_designpatterns()`. It adds three NEW fixture files and never
changes an existing one:

| Pattern | Folder in every language | Fixture |
|---|---|---|
| Template Method | `<lang>/behavioral/templatemethod/` | `designpatterns/fixtures/regression/templatemethod.json` |
| Visitor | `<lang>/behavioral/visitor/` | `designpatterns/fixtures/regression/visitor.json` |
| Interpreter | `<lang>/behavioral/interpreter/` | `designpatterns/fixtures/regression/interpreter.json` |

When this document and the generated fixture disagree, the fixture wins; report the disagreement.

## 0. Conventions

* **Names.** Concepts below are given once; each language uses its own casing
  (`format_row` → `formatRow` in Java/JS, `FormatRow` in Go, `format_row` in Python/Rust/R;
  `Csv` → `CSV` in Go identifiers).
* **"error"** in a fixture means the call must fail in the language's idiomatic way (exception,
  `Err`, error value, `stop()`). Tests only check that it fails, plus the error type where the
  language has one per concept.
* **Integers only.** Money is integer cents, weight integer grams. Expression values are 64-bit
  integers (Java `long`, Go `int64`, Rust `i64`, JS `number`, R double holding a whole number);
  fixtures stay inside ±(2^53 − 1).
* **Standard library only.**

---

## 1. Template Method — a data exporter

**Scenario.** Export a table (column names plus rows of string cells) as CSV or as a Markdown
table. The order of the steps never changes; only the steps themselves differ per format.

**Concepts and names.**

| Concept | Java | Python | Node.js | Go | Rust | R |
|---|---|---|---|---|---|---|
| abstract exporter, holds `columns`, owns `export` | `DataExporter` (abstract class, `export` is `final`) | `DataExporter` (ABC) | `DataExporter` (base class) | `DataExporter` struct + `ExportFormat` interface (steps), `BaseFormat` (default hooks, embedded) | trait `DataExporter` (`export` is a provided method) | R6 `DataExporter` |
| CSV | `CsvExporter(columns, includeHeader)` | `CsvExporter(columns, include_header=True)` | `CsvExporter(columns, {includeHeader})` | `NewCSVExporter(columns, includeHeader) (*DataExporter, error)` over `CSVFormat` | `CsvExporter::new(columns, include_header) -> Result` | `CsvExporter$new(columns, include_header = TRUE)` |
| Markdown | `MarkdownTableExporter(columns)` | `MarkdownTableExporter(columns)` | `MarkdownTableExporter(columns)` | `NewMarkdownTableExporter(columns)` over `MarkdownTableFormat` | `MarkdownTableExporter::new(columns) -> Result` | `MarkdownTableExporter$new(columns)` |
| result | `ExportResult(lines, steps)` record | `ExportResult` frozen dataclass | `{lines, steps}` frozen object | `ExportResult{Lines, Steps}` | `ExportResult { lines, steps }` | `list(lines =, steps =)` |
| factory by name | `DataExporters.create(format, columns)` | `create_exporter(format, columns)` | `createExporter(format, columns)` | `NewExporter(format, columns)` | `create_exporter(format, columns) -> Result<Box<dyn DataExporter>, _>` | `create_exporter(format, columns)` |

**Steps of `export(rows)`** (the template; subclasses cannot change it):

1. Check every row first: a row whose length differs from the number of columns is an error, and
   **nothing** is written (no `open`).
2. `open` — always; recorded as `"open"`.
3. Header hook `header_lines(columns) -> list<string>`; default returns no lines. Recorded as
   `"header"` **only if** it returned at least one line (an empty hook is a skipped step).
4. For each row, primitive operation `format_row(row) -> string` (no default); recorded as
   `"row:<n>"`, n counting from 1.
5. Footer hook `footer_lines(row_count) -> list<string>`; default returns no lines. Recorded as
   `"footer"` only if it returned at least one line.
6. `close` — always; recorded as `"close"`.

`export` returns `{lines, steps}`. An exporter can be reused; each call starts a fresh result.

**CSV** (RFC 4180): a field is quoted when it contains `,`, `"`, CR or LF; inside a quoted field
every `"` is doubled. Nothing else is quoted (an empty string stays empty, spaces are kept).
Header = the columns formatted like a row, only if `include_header`; no footer.

**Markdown**: each line is `"| " + cells joined by " | " + " |"`. Header hook returns two lines:
the column line and the separator `| --- | --- |` (one `---` per column). A cell's `|` becomes
`\|` and `\n` becomes `<br>` (pipe first). Footer hook returns `["", "_<n> rows_"]`, singular
`_1 row_`; the blank line ends the table (a text line right under a table would be read as a row).

**Factory formats**: `"csv"` (with header), `"csv_no_header"`, `"markdown"`; anything else is an
error. **Errors**: no columns (constructor), unknown format, row width mismatch.

**Fixture** `templatemethod.json`: `{"cases": [{name, format, columns, rows, expected}]}` where
`expected` is `{"lines": [...], "steps": [...]}` or `"error"`.

---

## 2. Visitor — tax and shipping on a shopping cart

**Scenario.** A cart holds three kinds of item. Operations over the cart (tax, shipping, total
weight, and any later one) are visitors; the item classes never change when an operation is added.

**Elements** (immutable, validated in the constructor): `Book`, `Electronics`, `Food`, each with
`name` (non-empty), `price_cents >= 0`, `weight_grams >= 0`, and `accept(visitor)` which calls
exactly one of `visitor.visit_book(this)`, `visit_electronics(this)`, `visit_food(this)` (double
dispatch). Element interface: `CartItem` (Java/Go/Rust trait/Python ABC; Node base class; R6 base
class in R). Factory `create_item(kind, name, price_cents, weight_grams)` with kinds `"book"`,
`"electronics"`, `"food"`; anything else, an empty name or a negative number is an error.

**Visitor interface** `CartVisitor` with the three `visit_*` methods (they return nothing; each
visitor accumulates its own result). Go: `CartVisitor` interface; Rust: trait taking `&mut self`.

**Object structure** `ShoppingCart`: `add(item)` (Java/Node/Python/R return the cart for
chaining), `items()` (insertion order), `accept(visitor)` visits every item in insertion order.

**Visitors in the lesson**

| Visitor | Rule per item | Results |
|---|---|---|
| `TaxVisitor` | book 0 %, electronics 18 %, food 5 % of the price, **rounded half up per item**: `(price * rate + 50) / 100` (integer division) | `per_item_cents()` (list, visit order), `total_cents()` = sum of the rounded item taxes |
| `ShippingVisitor` | book: 199 if weight ≤ 500 g else 399; electronics: 499 + 100 × ⌈weight / 1000⌉; food: max(150, 25 × ⌈weight / 100⌉) | `per_item_cents()`, `total_cents()` |
| `WeightVisitor` | the operation "added later": weight in grams | `total_grams()` |

Rounding per item, not on the sum, is the rule a till uses: two 10-cent food items pay 1 + 1 = 2
cents of tax, not round(1.0) = 1.

**Fixture** `visitor.json`: `{"tax_percent": {...}, "cases": [{name, items: [{kind, name,
price_cents, weight_grams}], expected}]}` where `expected` is `{tax_cents: [...],
tax_total_cents, shipping_cents: [...], shipping_total_cents, weight_total_grams}` or `"error"`
(an invalid item anywhere makes the whole case `"error"`).

---

## 3. Interpreter — integer arithmetic expressions

**Scenario.** Pricing rules written as text (`price * qty - qty / 10 * 100`) are parsed once into
an expression tree and evaluated against a variable context many times.

**Tokens** (`tokenize(source)`): whitespace (space, tab, CR, LF) is skipped; a number is one or
more ASCII digits (a literal above 2^53 − 1 = 9007199254740991 is an error; there are no
decimals and no signed literals); an identifier is `[A-Za-z_][A-Za-z0-9_]*` (case sensitive); the
operators are `+ - * / ( )`. Any other character is an error. Token type: `Token(kind, text)`
with kinds `NUMBER`, `IDENTIFIER`, `OPERATOR` (Java enum `TokenKind`, Go `TokenKind` constants,
Rust enum `Token`, Python/Node/R strings `"number"`, `"identifier"`, `"operator"`).

**Grammar** (recursive descent, one function per rule):

```
expression := term (("+" | "-") term)*          left associative
term       := unary (("*" | "/") unary)*        left associative
unary      := "-" unary | primary               unary minus binds tightest
primary    := NUMBER | IDENTIFIER | "(" expression ")"
```

The whole input must be consumed. Errors: empty input, unexpected end, unexpected token,
missing `)`, trailing tokens (`1 2`, `3 (4)`), `()`, more than 1000 tokens, more than 100 nested
levels of parentheses and unary minus.

The two limits are there because the parser and the tree both recurse: without them a caller
could send a rule of only `(` or `-` signs, or one long sum, and overflow the call stack. That
ends the whole process in Go and Rust. The constants are `MAX_TOKENS` and `MAX_NESTING`
(`Parser.MAX_TOKENS`, `Parser.MAX_NESTING` in Java, `MaxTokens`, `MaxNesting` in Go). The parser
checks both; `tokenize` alone has no limit. They are not in the fixtures.

**Expression tree** (interface `Expression` with `evaluate(context)` and `to_string()`):
`Number(value)`, `Variable(name)`, `Negate(operand)`, `Add`, `Subtract`, `Multiply`, `Divide`
(each `(left, right)`). Node.js names the number node `NumberLiteral` so it never shadows the
global `Number`. Go: types implementing `Expression` (`Eval(ctx) (int64, error)`,
`String()`); Rust: one `enum Expression` with variants of the same names.

**Evaluation**: `context` maps variable names to integers. Both operands are always evaluated,
left first (`0 * (1 / 0)` is an error). Errors: unknown variable, division by zero. `Divide`
truncates toward zero (`-7 / 2 = -3`, not Python's floor `-4`).

**Out of range** (not in the fixtures, which stay inside ±(2^53 − 1)): each language does what
is safe for its number type. Java throws `ArithmeticException` (`Math.*Exact`), Rust returns
`InterpreterError::Overflow` (checked arithmetic), R signals `expression_overflow_error` (class
`expression_error`) for a result beyond ±(2^53 − 1), because a double would silently drop digits.
Python's integers are unbounded; Go's `int64` wraps (documented); Node's `number` loses precision
beyond 2^53 (documented).

**Canonical string**: `Number` → its digits (a negative value prints with `-`), `Variable` → its
name, `Negate` → `(-x)`, binary → `(left op right)` with single spaces. `"((7))"` → `7`;
`"1 + 2 * 3"` → `(1 + (2 * 3))`. Parsing the canonical string again gives the same tree, as long
as it stays within the limits: it has one pair of parentheses per operator.

**Entry points**: `parse(source) -> Expression` (Java `Parser.parse`, Go `Parse`, Rust `parse`,
R `parse_expression` because `parse` is base R), and the convenience
`evaluate(source, context)` (`Interpreter.evaluate` in Java, `Evaluate` in Go, `evaluate_source`
in R). Error types: syntax error (`ExpressionSyntaxError` / `ErrSyntax` /
`InterpreterError::Syntax` / class `expression_syntax_error`), unknown variable
(`UnknownVariableError` / `ErrUnknownVariable` / `UnknownVariable` / `unknown_variable_error`),
division by zero (`DivisionByZeroError` / `ErrDivisionByZero` / `DivisionByZero` /
`division_by_zero_error`); Python's and Node's share a base `ExpressionError` (R:
class `expression_error` on every condition). Java's classes end in `Exception`
(`ExpressionSyntaxException`, `UnknownVariableException`, `DivisionByZeroException`, base
`ExpressionException`).

**Fixture** `interpreter.json`: `{"cases": [{name, variables, inputs: [source, ...], expected:
[...]}]}`; `expected[i]` is `"error"` when `inputs[i]` does not parse, otherwise
`{"canonical": to_string, "value": int or "error"}`.

---

## 4. Tests every language adds

* Unit: each pattern alone (hooks skipped and present, quoting, reuse of an exporter; double
  dispatch reaches the right method, a new visitor without touching elements, boundaries; tokens,
  precedence, associativity, every error kind, canonical round trip).
* Integration: (a) the cart's tax and shipping per item exported through both exporters; (b) an
  interpreted expression used as a pricing strategy of the existing `strategy` lesson, and
  per-kind shipping rules written as expressions inside a new visitor.
* Regression: every fixture case, plus named bugs:
  `csv` quotes inside a value must be doubled; a row width mismatch must fail before `open`;
  tax must be rounded per item, not on the total; subtraction must be left associative; division
  must truncate toward zero, not floor; a rule that is too long or nested too deeply must be a
  syntax error, not a stack overflow.
