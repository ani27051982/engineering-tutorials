"""Unit tests for the linear-time pattern matcher behind =~ and !~.

Author: Animesh Kumar Dubey
"""

import random
import re

import pytest

from stores.linregex import MAX_CACHED_STEPS, MAX_PATTERN, Pattern, PatternError, PatternTooCostly

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("pattern,yes,no", [
    ("api|web", ["api", "web"], ["ap", "apiweb", "xapi"]),
    ("5..", ["500", "503"], ["50", "5000"]),
    ("api-[a-c]+", ["api-a", "api-cab"], ["api-", "api-d"]),
    ("[^0-9]*", ["", "abc"], ["a1"]),
    (r"api\.v\d{1,2}", ["api.v1", "api.v12"], ["apixv1", "api.v123"]),
    ("(?:eu|us)-(west|east)-?1", ["eu-west-1", "us-east1"], ["eu-1"]),
    ("^5.*$", ["5", "500"], ["4", ""]),
    ("a{2,}", ["aa", "aaaa"], ["a"]),
    ("", [""], ["a"]),
    ("[]x-]+", ["]", "x-"], ["y"]),
    ("Z.*", ["Z\u00fcrich"], ["z"]),
])
def test_what_label_patterns_match(pattern, yes, no):
    p = Pattern(pattern)
    assert all(p.fullmatch(s) for s in yes) and not any(p.fullmatch(s) for s in no)


def test_same_answers_as_re_on_random_patterns():
    """Generated from pieces both understand; `$` is left out (in re it also matches before a last newline)."""
    rng = random.Random(1)
    atoms = ["a", "b", ".", "[ab]", "[^a]", "\\.", "\\d", "5", "(a|b)", "(?:ab|c)", "(a*b)", "(a|ab)", "|"]
    repeats = ["", "", "*", "+", "?", "{2}", "{1,3}", "{0,}", "*?"]
    compared = 0
    for _ in range(3_000):
        text = "".join(rng.choice(atoms) + rng.choice(repeats) for _ in range(rng.randint(1, 4)))
        if rng.random() < 0.3:
            text = "(" + text + ")" + rng.choice(["*", "+", "?", ""])
        try:
            expected = re.compile(text)
        except re.error:
            with pytest.raises(PatternError):
                Pattern(text)
            continue
        try:
            p = Pattern(text)
        except PatternError as e:
            assert "multiple repeat" in str(e)  # a++ is a possessive repeat in re and nothing here
            continue
        for _ in range(5):
            s = "".join(rng.choice("ab5.c") for _ in range(rng.randint(0, 6)))
            assert p.fullmatch(s) == (expected.fullmatch(s) is not None), (text, s)
            compared += 1
    assert compared > 5_000


@pytest.mark.parametrize("bad", [
    "(", ")", "a)", "[a", "a**", "*a", "{2}", "a{3,2}", "[z-a]", "\\", "^*",
    "(a)\\1", "(?=a)", "(?i)a", "[[:alpha:]]",  # not supported, as said in the module
    "a" * (MAX_PATTERN + 1), "(" * 40 + ")" * 40, "((a{100}){100}){100}", "a{1001}", "a{12345}",  # too big
])
def test_bad_and_oversized_patterns_are_refused(bad):
    with pytest.raises(PatternError):
        Pattern(bad)


def test_nested_repeats_take_one_step_per_character():
    """re.fullmatch would try 2**2000 ways here."""
    p = Pattern("(a+)+b")
    assert not p.fullmatch("a" * 2_000) and p.fullmatch("a" * 2_000 + "b")
    assert len(p._steps) <= 5  # every further letter repeats a step that is already known


def test_remembered_steps_are_bounded():
    p = Pattern(".*x")
    for i in range(3 * MAX_CACHED_STEPS):
        p.fullmatch(chr(0x4E00 + i))
    assert len(p._steps) <= MAX_CACHED_STEPS


def test_a_pattern_has_a_budget_for_new_steps():
    """Linear, but every letter of a random id is a new step with dozens of places: 20,000 ids took 17 s."""
    rng = random.Random(1)
    ids = ["".join(rng.choices("0123456789abcdef", k=32)) for _ in range(20_000)]
    with pytest.raises(PatternTooCostly):
        hostile = Pattern(".*[a-f].{0,30}x")
        for i in ids:
            hostile.fullmatch(i)
    for usual in ("[0-9a-f]+", ".*a.*", ".{8}.*(00|ff)", "(a|b|c).*[0-9]"):
        p = Pattern(usual)
        assert sum(p.fullmatch(i) for i in ids) == sum(re.fullmatch(usual, i) is not None for i in ids) > 0
        assert p._work < 5_000
