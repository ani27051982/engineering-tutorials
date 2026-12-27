# Interpreter

Package `behavioral.interpreter` · tests: `tests/unit/behavioral/interpreter/`, plus the integration and regression suites.

## How to run

`Interpreter.java` has a `main` that runs this lesson on a small example and prints one line per step: a pricing rule is tokenized, parsed once into an expression tree, printed in canonical form and evaluated against several contexts. Shows precedence and left-associativity, plus a syntax error, an unknown variable and division by zero.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.interpreter.Interpreter
# or without make:
mvn -q compile && java -cp target/classes behavioral.interpreter.Interpreter
```

## Concept
Represents each rule of a small language as a class and evaluates a sentence by evaluating its tree of objects. Here: integer arithmetic with variables, such as `price * qty - qty / 10 * price`. Behaviour matches `interpreter.json`.

## How it works
```
"(a + 1) * b" --Tokenizer--> ( a + 1 ) * b --Parser--> Multiply(Add(Variable a, Number 1), Variable b)
                                                       .evaluate(Map.of("a", 2L, "b", 5L)) == 15
                                                       .toString() == "((a + 1) * b)"
```
Grammar, one parser method per rule (recursive descent):
```
expression := term (("+" | "-") term)*      left associative
term       := unary (("*" | "/") unary)*    left associative
unary      := "-" unary | primary           binds tightest
primary    := NUMBER | IDENTIFIER | "(" expression ")"
```
- Tokens: ASCII digits (at most 2^53 − 1), identifiers `[A-Za-z_][A-Za-z0-9_]*`, `+ - * / ( )`; whitespace is skipped; anything else is a syntax error.
- Limits: at most 1000 tokens (`Parser.MAX_TOKENS`) and 100 nested levels of parentheses and unary minus (`Parser.MAX_NESTING`); more is a syntax error. Parser and tree both recurse, so without limits a caller could send 100,000 `(` and end the thread with a `StackOverflowError`.
- Nodes are records in a `sealed interface Expression`: `Number`, `Variable`, `Negate`, `Add`, `Subtract`, `Multiply`, `Divide`. Equal trees are `equals`.
- Both operands are always evaluated, left first. `Divide` truncates toward zero (Java's `/`, not `Math.floorDiv`).
- Arithmetic uses `Math.*Exact`: an overflow throws `ArithmeticException` instead of wrapping.
- `toString()` is canonical and fully parenthesised; parsing it again gives an equal tree (as long as it stays within the limits: it has one pair of parentheses per operator).

## When to use it
- A small, stable language written by users or configuration: pricing rules, filters, feature-flag conditions, spreadsheet-like formulas.
- The same sentence is evaluated many times with different data: parse once, keep the tree.

## Trade-offs
| Pro | Con |
|---|---|
| Each rule is a small class; a new operator is a record and a parser branch | One class per rule does not scale to big grammars (use a parser generator) |
| The tree is data: it can be printed, compared and checked before it runs | Walking objects is slower than compiled code |
| A bad rule fails when it is loaded, not at checkout | |

## API
| Member | Meaning |
|---|---|
| `Tokenizer.tokenize(source)` | `List<Token>`; `Token(TokenKind kind, String text)`, kinds `NUMBER`, `IDENTIFIER`, `OPERATOR` |
| `Parser.parse(source)` | `Expression`; malformed input: `ExpressionSyntaxException` |
| `Expression.evaluate(Map<String, Long>)` | `UnknownVariableException`, `DivisionByZeroException` |
| `Expression.toString()` | canonical text |
| `Interpreter.evaluate(source, context)` | parse and evaluate in one call |
| `ExpressionException` | base class of the three exceptions (an `IllegalArgumentException`) |

## Usage
```java
Expression rule = Parser.parse("price * qty - qty / 10 * price"); // every tenth item free
rule.evaluate(Map.of("price", 1000L, "qty", 25L)); // 23000
rule.toString(); // ((price * qty) - ((qty / 10) * price))
```

## Common mistakes
- Right recursion (`term ("-" expression)?`) makes `10 - 3 - 2` equal 9; use a loop for left-associative operators.
- `Math.floorDiv` instead of `/`: floor and truncation differ for negative results.
- Ignoring leftover tokens: `1 2` must be an error, not `1`.
- Short-circuiting `0 * x`: the contract evaluates both operands, so `0 * (1 / 0)` is an error.
