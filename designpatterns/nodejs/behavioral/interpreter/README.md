# Interpreter (Node.js)

**What it is.** Each rule of a small language is a class, and a sentence is
evaluated by evaluating its tree of objects. Here: integer arithmetic with
variables, such as `price * qty - qty / 10 * price`. Matches
`fixtures/regression/interpreter.json`.

## How it works

```
'(a + 1) * b' --tokenize--> ( a + 1 ) * b --Parser--> Multiply(Add(Variable a, NumberLiteral 1), Variable b)
                                                      .evaluate({a: 2, b: 5}) === 15
                                                      .toString() === '((a + 1) * b)'
```

Grammar, one parser method per rule:

```
expression := term (("+" | "-") term)*      left associative
term       := unary (("*" | "/") unary)*    left associative
unary      := "-" unary | primary           binds tightest
primary    := NUMBER | IDENTIFIER | "(" expression ")"
```

- Tokens: ASCII digits (at most `Number.MAX_SAFE_INTEGER`, checked with
  `BigInt` because `Number('9007199254740993')` already rounds), identifiers
  `[A-Za-z_][A-Za-z0-9_]*`, `+ - * / ( )`; anything else is a syntax error.
- Limits: at most 1000 tokens (`MAX_TOKENS`) and 100 nested levels of parentheses
  and unary minus (`MAX_NESTING`); more is a syntax error. Parser and tree both
  recurse, so without limits a caller could send 100,000 `(` and exceed the call
  stack.
- Nodes: `NumberLiteral` (not `Number`, which would shadow the global),
  `Variable`, `Negate`, `Add`, `Subtract`, `Multiply`, `Divide`.
- Both operands are always evaluated, left first. `Divide` uses `Math.trunc`
  (toward zero). Results never contain `-0`.
- A context is a plain object (own properties only, so `toString` is not a
  variable) or a `Map`.
- `toString()` is canonical and fully parenthesised.

**When to use it.** A small, stable language written by users or
configuration (pricing rules, filters, flag conditions), evaluated many times:
parse once, keep the tree.

## Trade-offs

- **Pro:** each rule is a small class; the tree can be printed, compared and
  checked before it runs, so a bad rule fails when it is loaded.
- **Con:** one class per rule does not scale to big grammars.
- **Con:** results are exact only up to 2^53 − 1.
- Never use `eval` or `new Function` for user formulas.

## API

| Member | Description |
|---|---|
| `tokenize(source)` | `[{kind, text}]`, kinds in `TokenKind` |
| `parse(source)` / `new Parser(source).parse()` | expression tree; `ExpressionSyntaxError` |
| `expr.evaluate(context)` | `UnknownVariableError`, `DivisionByZeroError` |
| `expr.toString()` | canonical text |
| `evaluate(source, context)` | parse and evaluate in one call |
| `ExpressionError` | base class of the three errors |

## Usage

```js
const rule = parse('price * qty - qty / 10 * price'); // every tenth item free
rule.evaluate({ price: 1000, qty: 25 }); // 23000
rule.toString(); // '((price * qty) - ((qty / 10) * price))'
```

## Common mistakes

- Right recursion making `10 - 3 - 2` equal 9.
- `Math.floor` instead of `Math.trunc` for the division.
- Looking variables up with `context[name]`, which finds `toString` on every
  object.
- Ignoring leftover tokens (`1 2` must be an error).

## How to run

`expression.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/interpreter/expression.js
```
