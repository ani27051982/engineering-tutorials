"""A small regular expression matcher whose time grows with the text, never exponentially.

Label matchers (``=~`` and ``!~``) take a pattern from the query string, so
anybody who may run a query chooses it. Python's ``re`` backtracks: a pattern
such as ``(a+)+b`` tried on forty letters ``a`` makes it try every way of
splitting them, which takes longer than anyone will wait, and the store's lock
is held meanwhile. Prometheus uses RE2 for exactly this reason. RE2 walks the
text once and keeps the *set* of places in the pattern it could be in; this
module does the same (Thompson, 1968), and remembers each step it has already
worked out, which is a DFA built only as far as it is needed.

Linear is not the same as cheap: ``.*[a-f].{0,200}x`` can be in 200 places at
once, and on random ids nearly every letter is a step not seen before. So a
pattern also has a budget (:data:`MAX_WORK`) for working out new steps, and
:class:`PatternTooCostly` ends it.

Supported: literals, ``.``, ``[...]``, ``\\d \\w \\s`` and their negations, escaped
punctuation, ``(...)`` and ``(?:...)``, ``|``, ``* + ? {n} {n,} {n,m}`` (a lazy
``?`` after them changes nothing, as only yes or no is asked), ``^`` and ``$``.
Not supported, as in RE2: back-references and look-around; ``{,n}`` is plain
text there and here, while ``re`` reads it as ``{0,n}``. Patterns are
anchored on both sides, as in PromQL. Pattern length, nesting and size are
limited.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import re

MAX_PATTERN = 500
MAX_DEPTH = 30
#: States of the automaton; ``(a{100}){100}`` would need more.
MAX_STATES = 1_000
#: Remembered steps per pattern, so that a hostile pattern cannot fill the memory either.
MAX_CACHED_STEPS = 5_000
#: Places looked at while working out new steps, for one pattern: about half a second of Python.
#: A usual pattern needs about a thousand for any number of values, as its steps repeat.
MAX_WORK = 1_000_000

_REPEAT = re.compile(r"\{([0-9]+)(,([0-9]*))?\}")


class PatternError(ValueError):
    """The pattern is not valid, not supported or too big."""


class PatternTooCostly(Exception):
    """The pattern used up its :data:`MAX_WORK` on the texts it was tried on."""


class _Compiler:
    """Recursive descent over the pattern; every ``build`` returns ``(start, end)`` states."""

    def __init__(self, pattern: str) -> None:
        self.p = pattern
        self.i = 0
        self.atoms: list[tuple[object, int] | None] = []  # state -> (one-character test, next state)
        self.eps: list[list[tuple[str, int]]] = []  # state -> [(condition: "", "^" or "$", next state)]

    def state(self) -> int:
        if len(self.eps) >= MAX_STATES:
            raise PatternError("pattern too large")
        self.atoms.append(None)
        self.eps.append([])
        return len(self.eps) - 1

    def peek(self) -> str:
        return self.p[self.i] if self.i < len(self.p) else ""

    # ---- parsing into a tree: ("atom", test) | ("assert", c) | ("cat"|"alt", [...]) | ("rep", node, lo, hi)
    def alternation(self, depth: int = 0):
        if depth > MAX_DEPTH:
            raise PatternError("pattern nested too deeply")
        branches = [self.sequence(depth)]
        while self.peek() == "|":
            self.i += 1
            branches.append(self.sequence(depth))
        return ("alt", branches)

    def sequence(self, depth: int):
        items = []
        while self.peek() not in ("", "|", ")"):
            items.append(self.repeated(depth))
        return ("cat", items)

    def repeated(self, depth: int):
        node = self.atom(depth)
        c, bounds = self.peek(), _REPEAT.match(self.p, self.i)
        if c and c in "*+?":
            self.i += 1
            lo, hi = {"*": (0, None), "+": (1, None), "?": (0, 1)}[c]
        elif bounds:
            self.i = bounds.end()
            lo = int(bounds.group(1))
            hi = lo if bounds.group(2) is None else int(bounds.group(3)) if bounds.group(3) else None
            if hi is not None and hi < lo:
                raise PatternError("bad repeat interval")
        else:
            return node
        if node[0] == "assert":
            raise PatternError("nothing to repeat")
        if self.peek() == "?":  # lazy: the same yes or no
            self.i += 1
        if (self.peek() and self.peek() in "*+?") or _REPEAT.match(self.p, self.i):
            raise PatternError("multiple repeat")
        return ("rep", node, lo, hi)

    def atom(self, depth: int):
        c = self.peek()
        self.i += 1
        if c == "(":
            if self.p.startswith("?:", self.i):
                self.i += 2
            elif self.peek() == "?":
                raise PatternError("look-around, flags and named groups are not supported")
            node = self.alternation(depth + 1)
            if self.peek() != ")":
                raise PatternError("missing )")
            self.i += 1
            return node
        if c in ("*", "+", "?") or _REPEAT.match(self.p, self.i - 1):
            raise PatternError("nothing to repeat")
        if c in ("^", "$"):
            return ("assert", c)
        if c == "[":
            return ("atom", self.char_class())
        if c == "\\":
            e = self.peek()
            self.i += 1
            if e == "" or (e.isalnum() and e not in "dDwWsStnr"):
                raise PatternError(f"unsupported escape \\{e}")
            return ("atom", re.compile("\\" + e).fullmatch)
        if c == ".":
            return ("atom", re.compile(".").fullmatch)
        return ("atom", c.__eq__)

    def char_class(self):
        start = self.i - 1
        if self.peek() == "^":
            self.i += 1
        first = True
        while self.peek() != "]" or first:
            if self.peek() == "":
                raise PatternError("missing ]")
            if self.peek() == "[":
                raise PatternError("write \\[ inside a character class")
            self.i += 2 if self.peek() == "\\" else 1
            first = False
        self.i += 1
        try:
            # One class against one character: re has nothing to backtrack over here.
            return re.compile(self.p[start:self.i]).fullmatch
        except re.error as e:
            raise PatternError(str(e)) from None

    # ---- the tree into states
    def build(self, node) -> tuple[int, int]:
        kind = node[0]
        a = self.state()
        if kind in ("atom", "assert"):
            b = self.state()
            if kind == "atom":
                self.atoms[a] = (node[1], b)
            else:
                self.eps[a].append((node[1], b))
            return a, b
        if kind == "cat":
            end = a
            for item in node[1]:
                s, e = self.build(item)
                self.eps[end].append(("", s))
                end = e
            return a, end
        b = self.state()
        if kind == "alt":
            for branch in node[1]:
                s, e = self.build(branch)
                self.eps[a].append(("", s))
                self.eps[e].append(("", b))
            return a, b
        _, inner, lo, hi = node
        end = a
        for _ in range(lo):
            s, e = self.build(inner)
            self.eps[end].append(("", s))
            end = e
        if hi is None:
            s, e = self.build(inner)
            self.eps[end] += [("", s), ("", b)]
            self.eps[e] += [("", s), ("", b)]
        else:
            self.eps[end].append(("", b))
            for _ in range(hi - lo):
                s, e = self.build(inner)
                self.eps[end].append(("", s))
                self.eps[e].append(("", b))
                end = e
        return a, b


class Pattern:
    """A compiled pattern, made for one query: its budget covers every text it is tried on.

    Not thread-safe (it remembers steps): the service calls it under its lock.
    """

    def __init__(self, pattern: str) -> None:
        if len(pattern) > MAX_PATTERN:
            raise PatternError(f"pattern longer than {MAX_PATTERN} characters")
        c = _Compiler(pattern)
        tree = c.alternation()
        if c.peek():
            raise PatternError("unbalanced )")
        start, self._end = c.build(tree)
        self._atoms, self._eps = c.atoms, c.eps
        self._first = self._closure({start}, "^")
        self._steps: dict[tuple[frozenset[int], str], frozenset[int]] = {}
        self._work = 0

    def _closure(self, states, condition: str = "") -> frozenset[int]:
        """``states`` and all that is reachable from them without reading a character."""
        seen, todo = set(states), list(states)
        while todo:
            for needs, nxt in self._eps[todo.pop()]:
                if nxt not in seen and (not needs or needs in condition):
                    seen.add(nxt)
                    todo.append(nxt)
        return frozenset(seen)

    def fullmatch(self, text: str) -> bool:
        """Does the pattern match all of ``text``? At most one step per character."""
        current = self._first
        for ch in text:
            key = (current, ch)
            nxt = self._steps.get(key)
            if nxt is None:
                self._work += len(current)
                if self._work > MAX_WORK:
                    raise PatternTooCostly("the pattern needs too many steps on these values: make it simpler")
                nxt = self._closure({self._atoms[s][1] for s in current if self._atoms[s] and self._atoms[s][0](ch)})
                if len(self._steps) >= MAX_CACHED_STEPS:
                    self._steps.clear()
                self._steps[key] = nxt
            current = nxt
            if not current:
                return False
        return self._end in current or self._end in self._closure(current, "$" if text else "^$")
