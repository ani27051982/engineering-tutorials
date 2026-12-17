"""Unit tests for the Interpreter pattern (behavioral/interpreter).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.interpreter import (
    IDENTIFIER,
    NUMBER,
    OPERATOR,
    Add,
    Divide,
    DivisionByZeroError,
    ExpressionError,
    ExpressionSyntaxError,
    Multiply,
    Negate,
    Number,
    Subtract,
    Token,
    UnknownVariableError,
    Variable,
    evaluate,
    parse,
    tokenize,
)

pytestmark = pytest.mark.unit


def test_tokenize_kinds_and_whitespace() -> None:
    assert tokenize(" 12+x_1\t*(\n_y)") == [
        Token(NUMBER, "12"),
        Token(OPERATOR, "+"),
        Token(IDENTIFIER, "x_1"),
        Token(OPERATOR, "*"),
        Token(OPERATOR, "("),
        Token(IDENTIFIER, "_y"),
        Token(OPERATOR, ")"),
    ]


@pytest.mark.parametrize("source", ["2 $ 3", "1.5", "é", "\u212a", "9007199254740992"])
def test_tokenize_rejects_bad_characters_and_huge_literals(source: str) -> None:
    with pytest.raises(ExpressionSyntaxError):
        tokenize(source)


def test_parse_builds_the_expected_tree() -> None:
    assert parse("1 + 2 * x") == Add(Number(1), Multiply(Number(2), Variable("x")))
    assert parse("-(a - 1)") == Negate(Subtract(Variable("a"), Number(1)))


@pytest.mark.parametrize(
    ("source", "canonical", "value"),
    [
        ("1 + 2 * 3", "(1 + (2 * 3))", 7),
        ("(1 + 2) * 3", "((1 + 2) * 3)", 9),
        ("10 - 3 - 2", "((10 - 3) - 2)", 5),
        ("100 / 10 / 5", "((100 / 10) / 5)", 2),
        ("-7 / 2", "((-7) / 2)", -3),
        ("7 / -2", "(7 / (-2))", -3),
        ("--4", "(-(-4))", 4),
        ("((7))", "7", 7),
    ],
)
def test_precedence_associativity_and_canonical_form(source: str, canonical: str, value: int) -> None:
    tree = parse(source)
    assert tree.to_string() == canonical
    assert str(tree) == canonical
    assert tree.evaluate({}) == value


def test_canonical_string_parses_back_to_the_same_tree() -> None:
    tree = parse("a * -b + c / (d - 1)")
    assert parse(tree.to_string()) == tree


def test_variables_come_from_the_context_and_one_tree_serves_many_contexts() -> None:
    tree = parse("price * qty")
    assert tree.evaluate({"price": 1999, "qty": 3}) == 5997
    assert tree.evaluate({"price": 5, "qty": 0}) == 0


def test_unknown_variable_is_case_sensitive() -> None:
    with pytest.raises(UnknownVariableError):
        evaluate("Price", {"price": 1})


@pytest.mark.parametrize("source", ["1 / 0", "1 / (2 - 2)", "0 * (1 / 0)"])
def test_division_by_zero(source: str) -> None:
    with pytest.raises(DivisionByZeroError):
        evaluate(source)


@pytest.mark.parametrize("source", ["", "  ", "1 +", "(1 + 2", "1 + 2)", "1 2", "* 3", "()", "3 (4)", "-"])
def test_syntax_errors(source: str) -> None:
    with pytest.raises(ExpressionSyntaxError):
        parse(source)


def test_all_errors_share_one_base_class() -> None:
    for source in ["1 +", "x", "1 / 0"]:
        with pytest.raises(ExpressionError):
            evaluate(source)


def test_nodes_can_be_built_by_hand() -> None:
    tree = Divide(Number(-9), Number(4))
    assert tree.to_string() == "(-9 / 4)"
    assert tree.evaluate({}) == -2
