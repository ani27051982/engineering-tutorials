"""Interpreter: a tiny integer arithmetic language, parsed into a tree of objects.

Each grammar rule becomes a class, and each class knows how to evaluate
itself. ``(price + 1) * qty`` becomes::

    Multiply(Add(Variable("price"), Number(1)), Variable("qty"))

and ``evaluate({"price": 9, "qty": 2})`` walks that tree: a ``Multiply``
evaluates its two children and multiplies the results. Parsing happens once;
the same tree can be evaluated against many contexts.

The pipeline is ``tokenize`` (text -> tokens) then ``Parser`` (tokens -> tree,
recursive descent, one method per grammar rule)::

    expression := term (("+" | "-") term)*      left associative
    term       := unary (("*" | "/") unary)*    left associative
    unary      := "-" unary | primary           binds tightest
    primary    := NUMBER | IDENTIFIER | "(" expression ")"

Integers only. Division truncates toward zero (``-7 / 2 == -3``), unlike
Python's ``//``, which floors (``-7 // 2 == -4``). Results match
``fixtures/regression/interpreter.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from abc import ABC, abstractmethod
from collections.abc import Mapping
from dataclasses import dataclass

#: Largest number literal: 2**53 - 1, so JavaScript and R can hold every literal exactly.
MAX_LITERAL = 2**53 - 1
#: Most tokens one expression may have; every operator adds a level to the tree.
MAX_TOKENS = 1000
#: Deepest nesting of parentheses and unary minus, counted together.
MAX_NESTING = 100

NUMBER = "number"
IDENTIFIER = "identifier"
OPERATOR = "operator"


class ExpressionError(ValueError):
    """Base class of every interpreter error."""


class ExpressionSyntaxError(ExpressionError):
    """The text is not a valid expression."""


class UnknownVariableError(ExpressionError):
    """The context has no value for a variable used by the expression."""


class DivisionByZeroError(ExpressionError):
    """The right operand of ``/`` evaluated to 0."""


@dataclass(frozen=True)
class Token:
    """One token: ``kind`` is ``number``, ``identifier`` or ``operator``."""

    kind: str
    text: str


def _is_identifier_start(ch: str) -> bool:
    # Explicit ASCII ranges: str.isalpha() would also accept "é", and
    # ch.lower() maps the Kelvin sign (U+212A) to "k".
    return ch == "_" or "a" <= ch <= "z" or "A" <= ch <= "Z"


def _to_int(digits: str) -> int:
    # Leading zeros do not count, and int() refuses more than 4300 digits.
    return int(digits.lstrip("0") or "0")


def _fits(digits: str) -> bool:
    # More than 16 significant digits cannot be <= 2^53 - 1.
    return len(digits.lstrip("0")) <= 16 and _to_int(digits) <= MAX_LITERAL


def tokenize(source: str) -> list[Token]:
    """Split ``source`` into tokens, skipping spaces, tabs and line breaks.

    Raises:
        ExpressionSyntaxError: for any other character or a literal above ``MAX_LITERAL``.
    """
    tokens: list[Token] = []
    i = 0
    while i < len(source):
        ch = source[i]
        if ch in " \t\r\n":
            i += 1
        elif "0" <= ch <= "9":
            j = i
            while j < len(source) and "0" <= source[j] <= "9":
                j += 1
            if not _fits(source[i:j]):
                raise ExpressionSyntaxError(f"number {source[i:j]} is too large")
            tokens.append(Token(NUMBER, source[i:j]))
            i = j
        elif _is_identifier_start(ch):
            j = i
            while j < len(source) and (_is_identifier_start(source[j]) or "0" <= source[j] <= "9"):
                j += 1
            tokens.append(Token(IDENTIFIER, source[i:j]))
            i = j
        elif ch in "+-*/()":
            tokens.append(Token(OPERATOR, ch))
            i += 1
        else:
            raise ExpressionSyntaxError(f"unexpected character {ch!r} at position {i}")
    return tokens


class Expression(ABC):
    """A node of the expression tree."""

    @abstractmethod
    def evaluate(self, context: Mapping[str, int]) -> int:
        """Compute the value with variables taken from ``context``."""

    @abstractmethod
    def to_string(self) -> str:
        """Canonical, fully parenthesised text; parsing it again gives the same tree."""

    def __str__(self) -> str:
        """Same as ``to_string``."""
        return self.to_string()


@dataclass(frozen=True)
class Number(Expression):
    """An integer literal."""

    value: int

    def evaluate(self, context: Mapping[str, int]) -> int:
        """The literal itself."""
        return self.value

    def to_string(self) -> str:
        """The digits."""
        return str(self.value)


@dataclass(frozen=True)
class Variable(Expression):
    """A name looked up in the context at evaluation time."""

    name: str

    def evaluate(self, context: Mapping[str, int]) -> int:
        """The context's value for ``name``.

        Raises:
            UnknownVariableError: if the context has no such name.
        """
        if self.name not in context:
            raise UnknownVariableError(f"unknown variable {self.name!r}")
        return context[self.name]

    def to_string(self) -> str:
        """The name."""
        return self.name


@dataclass(frozen=True)
class Negate(Expression):
    """Unary minus."""

    operand: Expression

    def evaluate(self, context: Mapping[str, int]) -> int:
        """Minus the operand."""
        return -self.operand.evaluate(context)

    def to_string(self) -> str:
        """``(-operand)``."""
        return f"(-{self.operand.to_string()})"


@dataclass(frozen=True)
class BinaryExpression(Expression):
    """Shared shape of the four binary operators; subclasses supply ``symbol`` and ``apply``."""

    left: Expression
    right: Expression

    symbol = "?"

    def evaluate(self, context: Mapping[str, int]) -> int:
        """Evaluate left, then right (always both), then combine."""
        return self.apply(self.left.evaluate(context), self.right.evaluate(context))

    @abstractmethod
    def apply(self, left: int, right: int) -> int:
        """Combine two already evaluated operands."""

    def to_string(self) -> str:
        """``(left op right)``."""
        return f"({self.left.to_string()} {self.symbol} {self.right.to_string()})"


@dataclass(frozen=True)
class Add(BinaryExpression):
    """``left + right``."""

    symbol = "+"

    def apply(self, left: int, right: int) -> int:
        """Sum."""
        return left + right


@dataclass(frozen=True)
class Subtract(BinaryExpression):
    """``left - right``."""

    symbol = "-"

    def apply(self, left: int, right: int) -> int:
        """Difference."""
        return left - right


@dataclass(frozen=True)
class Multiply(BinaryExpression):
    """``left * right``."""

    symbol = "*"

    def apply(self, left: int, right: int) -> int:
        """Product."""
        return left * right


@dataclass(frozen=True)
class Divide(BinaryExpression):
    """``left / right``, truncated toward zero."""

    symbol = "/"

    def apply(self, left: int, right: int) -> int:
        """Quotient truncated toward zero.

        Raises:
            DivisionByZeroError: if ``right`` is 0.
        """
        if right == 0:
            raise DivisionByZeroError("division by zero")
        # Python's // floors (-7 // 2 == -4); every other language here truncates.
        quotient = abs(left) // abs(right)
        return quotient if (left >= 0) == (right >= 0) else -quotient


_BINARY: dict[str, type[Add] | type[Subtract] | type[Multiply] | type[Divide]] = {
    "+": Add,
    "-": Subtract,
    "*": Multiply,
    "/": Divide,
}


class Parser:
    """Recursive-descent parser: one method per grammar rule."""

    def __init__(self, source: str) -> None:
        """Tokenize ``source``; parsing happens in ``parse``."""
        self._tokens = tokenize(source)
        self._pos = 0
        self._nesting = 0

    def parse(self) -> Expression:
        """Parse the whole input.

        Raises:
            ExpressionSyntaxError: for empty input, a stray or missing token,
                tokens left over after a complete expression, more than
                ``MAX_TOKENS`` tokens or nesting deeper than ``MAX_NESTING``.
        """
        # Parser and tree are recursive: without limits a long or deeply nested
        # input ends in a RecursionError instead of a syntax error.
        if len(self._tokens) > MAX_TOKENS:
            raise ExpressionSyntaxError(f"more than {MAX_TOKENS} tokens")
        tree = self._expression()
        if self._pos < len(self._tokens):
            raise ExpressionSyntaxError(f"unexpected {self._tokens[self._pos].text!r} after the expression")
        return tree

    def _peek_operator(self, symbols: str) -> str | None:
        if self._pos < len(self._tokens):
            token = self._tokens[self._pos]
            if token.kind == OPERATOR and token.text in symbols:
                return token.text
        return None

    def _next(self) -> Token:
        if self._pos >= len(self._tokens):
            raise ExpressionSyntaxError("unexpected end of input")
        token = self._tokens[self._pos]
        self._pos += 1
        return token

    def _enter(self) -> None:
        self._nesting += 1
        if self._nesting > MAX_NESTING:
            raise ExpressionSyntaxError(f"nested deeper than {MAX_NESTING} levels")

    def _expression(self) -> Expression:
        node = self._term()
        # A loop, not recursion on the right, is what makes "10 - 3 - 2" mean (10 - 3) - 2.
        while (op := self._peek_operator("+-")) is not None:
            self._pos += 1
            node = _BINARY[op](node, self._term())
        return node

    def _term(self) -> Expression:
        node = self._unary()
        while (op := self._peek_operator("*/")) is not None:
            self._pos += 1
            node = _BINARY[op](node, self._unary())
        return node

    def _unary(self) -> Expression:
        if self._peek_operator("-") is not None:
            self._pos += 1
            self._enter()
            operand = self._unary()
            self._nesting -= 1
            return Negate(operand)
        return self._primary()

    def _primary(self) -> Expression:
        token = self._next()
        if token.kind == NUMBER:
            return Number(_to_int(token.text))
        if token.kind == IDENTIFIER:
            return Variable(token.text)
        if token.text == "(":
            self._enter()
            inner = self._expression()
            if self._peek_operator(")") is None:
                raise ExpressionSyntaxError("expected ')'")
            self._pos += 1
            self._nesting -= 1
            return inner
        raise ExpressionSyntaxError(f"unexpected {token.text!r}")


def parse(source: str) -> Expression:
    """Parse ``source`` into an expression tree.

    Raises:
        ExpressionSyntaxError: if ``source`` is not a valid expression.
    """
    return Parser(source).parse()


def evaluate(source: str, context: Mapping[str, int] | None = None) -> int:
    """Parse and evaluate in one call (parse once and reuse the tree when evaluating often).

    Raises:
        ExpressionError: any syntax or evaluation error.
    """
    return parse(source).evaluate(context or {})


def main() -> None:
    """Demo: parse expressions into trees once, evaluate them against contexts, and the error kinds.

    Run from ``designpatterns/python``::

        python3 -m behavioral.interpreter.expression
    """
    print("== Interpreter (integer expressions) ==")
    print(f"tokenize('(price + 1) * qty') -> {[t.text for t in tokenize('(price + 1) * qty')]}")
    tree = parse("(price + 1) * qty")
    print(f"parse -> {tree!r}")
    print(f"to_string -> {tree}")
    # Parse once, evaluate many times with different contexts.
    for context in ({"price": 9, "qty": 2}, {"price": 99, "qty": 3}):
        print(f"evaluate({context}) -> {tree.evaluate(context)}")
    print(f"'10 - 3 - 2' (left associative) -> {evaluate('10 - 3 - 2')}")
    print(f"'2 + 3 * 4' (precedence) -> {evaluate('2 + 3 * 4')}")
    print(f"'-7 / 2' (truncates toward zero, Python's // gives {-7 // 2}) -> {evaluate('-7 / 2')}")
    print(f"'--5' (nested unary minus) -> {evaluate('--5')}")
    for source, context in (("1 / (x - x)", {"x": 4}), ("price * tax", {"price": 5}), ("2 +", {}), ("3 $ 4", {})):
        try:
            evaluate(source, context)
        except ExpressionError as exc:
            print(f"evaluate({source!r}) -> error: {type(exc).__name__}: {exc}")


if __name__ == "__main__":
    main()
