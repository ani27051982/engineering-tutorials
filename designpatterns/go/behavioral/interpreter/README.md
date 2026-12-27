# Interpreter (Go)

**What it is.** Each rule of a small language is a type, and a sentence is
evaluated by evaluating its tree of values. Integer arithmetic with
variables: `price * qty - qty / 10 * price`.

Results match `fixtures/regression/interpreter.json`.

## How it works

```text
"(a + 1) * b"  --Tokenize-->  ( a + 1 ) * b  --Parse-->  Multiply{Add{Variable{"a"}, Number{1}}, Variable{"b"}}
                                                         .Eval(map[string]int64{"a": 2, "b": 5}) == 15
                                                         .String() == "((a + 1) * b)"
```

Grammar (recursive descent, one parser method per rule):

```text
expression := term (("+" | "-") term)*      left associative
term       := unary (("*" | "/") unary)*    left associative
unary      := "-" unary | primary           binds tightest
primary    := NUMBER | IDENTIFIER | "(" expression ")"
```

* Tokens: ASCII digits (at most 2^53 − 1), identifiers `[A-Za-z_][A-Za-z0-9_]*`,
  `+ - * / ( )`; whitespace is skipped; anything else is `ErrSyntax`.
* Limits: at most 1000 tokens (`MaxTokens`) and 100 nested levels of parentheses
  and unary minus (`MaxNesting`); more is `ErrSyntax`. Parser and tree both
  recurse, and a goroutine stack above 1 GB ends the whole process: 4 million
  `(` were enough, and `recover` cannot catch it.
* Nodes: `Number`, `Variable`, `Negate`, `Add`, `Subtract`, `Multiply`,
  `Divide`, all implementing `Expression` (`Eval`, `String`).
* Both operands are always evaluated, left first.
* `Divide` truncates toward zero (`-7 / 2 == -3`), which is Go's own `/`.
* `String()` is canonical and fully parenthesised; parsing it again gives an
  equal tree (as long as it stays within the limits: it has one pair of
  parentheses per operator).

## When to use it

* A small, stable language that users or configuration write: pricing rules,
  filters, feature-flag conditions, spreadsheet-like formulas.
* The same sentence is evaluated many times against different data, so parse
  once and keep the tree.

## Trade-offs

* Pro: each rule is a small type; adding an operator is a node type and a
  parser line.
* Pro: the tree is data, so it can be printed, compared or checked before it
  runs (a bad rule fails when it is loaded, not at checkout).
* Con: one type per rule does not scale to big grammars; use a parser
  generator there.
* Con: walking a tree of interface values is slower than compiled code.
* Go note: values are `int64`; arithmetic outside that range wraps around
  (Go's rule). The fixtures stay within ±(2^53 − 1).

## API

```go
var ErrSyntax, ErrUnknownVariable, ErrDivisionByZero error   // test with errors.Is
const MaxLiteral = 1<<53 - 1; const MaxTokens = 1000; const MaxNesting = 100

type TokenKind int                 // TokenNumber, TokenIdentifier, TokenOperator
type Token struct { Kind TokenKind; Text string }
func Tokenize(source string) ([]Token, error)

type Expression interface { Eval(ctx map[string]int64) (int64, error); String() string }
type Number struct{ Value int64 }
type Variable struct{ Name string }
type Negate struct{ Operand Expression }
type Add, Subtract, Multiply, Divide struct{ Left, Right Expression }

func Parse(source string) (Expression, error)
func Evaluate(source string, ctx map[string]int64) (int64, error)
```

## Usage

```go
rule, err := interpreter.Parse("price * qty - qty / 10 * price") // every tenth item free
if err != nil { /* reject the rule when it is loaded */ }
total, _ := rule.Eval(map[string]int64{"price": 1000, "qty": 25}) // 23000
_ = rule.String() // "((price * qty) - ((qty / 10) * price))"
```

## Common mistakes

* Right recursion (`term ("-" expression)?`) makes `10 - 3 - 2` equal 9; use a
  loop for left-associative operators.
* Porting the division from a language that floors (Python's `//`) and
  getting `-4` for `-7 / 2`.
* Short-circuiting `0 * x` and skipping an error in `x`.
* Accepting leftover tokens: `1 2` must be an error, not `1`.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./behavioral/interpreter/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
