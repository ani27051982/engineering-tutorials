"""Reference implementations: Template Method, Visitor and Interpreter (group ``gof3``).

Three classic Gang-of-Four behavioral patterns, each written for clarity so the
six language implementations can be audited against it:

* ``templatemethod``  a data exporter: ``DataExporter.export(rows)`` is the fixed
                      algorithm (open, header hook, rows, footer hook, close);
                      ``CsvExporter`` and ``MarkdownTableExporter`` fill in the steps.
* ``visitor``         a shopping cart of ``Book``, ``Electronics`` and ``Food``
                      items visited by ``TaxVisitor``, ``ShippingVisitor`` and
                      ``WeightVisitor`` (double dispatch through ``accept``).
* ``interpreter``     an integer arithmetic language: tokenizer, recursive-descent
                      parser, expression tree with ``evaluate`` and a canonical
                      fully parenthesised ``to_string``.

The contract (names in every language, tie-breaks, error cases, fixture shapes)
is ``designpatterns/contracts/gof3.md``. When the contract and the generated
fixture disagree, the fixture wins.

``extend(files)`` adds three NEW keys (``templatemethod``, ``visitor``,
``interpreter``) and never touches an existing one; ``build_designpatterns()``
checks that.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any, Callable

ERROR = "error"


def _attempt(fn: Callable[[], Any]) -> Any:
    """Run ``fn()``; a ``ValueError`` (the error type of every reference here) becomes ``"error"``."""
    try:
        return fn()
    except ValueError:
        return ERROR


# --------------------------------------------------------------------------
# Template Method: data exporter
# --------------------------------------------------------------------------
class DataExporter:
    """The template: ``export`` fixes the order of the steps, subclasses fill them in.

    Steps, in order (each one that runs is recorded in ``steps``):

    1. ``open``                         always
    2. ``header``  -> ``header_lines``  hook; recorded only if it returns at least one line
    3. ``row:<n>`` -> ``format_row``    once per row, n counts from 1
    4. ``footer``  -> ``footer_lines``  hook; recorded only if it returns at least one line
    5. ``close``                        always

    Every row is checked before ``open``: a row whose length differs from the
    number of columns is an error and nothing is written.
    """

    def __init__(self, columns: list[str]) -> None:
        if not columns:
            raise ValueError("at least one column is required")
        self.columns = list(columns)

    # hooks with a default: "write nothing"
    def header_lines(self, columns: list[str]) -> list[str]:
        return []

    def footer_lines(self, row_count: int) -> list[str]:
        return []

    def format_row(self, row: list[str]) -> str:  # primitive operation, no default
        raise NotImplementedError

    def export(self, rows: list[list[str]]) -> dict[str, list[str]]:
        for row in rows:
            if len(row) != len(self.columns):
                raise ValueError("row width does not match the columns")
        lines: list[str] = []
        steps = ["open"]
        header = self.header_lines(self.columns)
        if header:
            steps.append("header")
            lines.extend(header)
        for n, row in enumerate(rows, start=1):
            steps.append(f"row:{n}")
            lines.append(self.format_row(row))
        footer = self.footer_lines(len(rows))
        if footer:
            steps.append("footer")
            lines.extend(footer)
        steps.append("close")
        return {"lines": lines, "steps": steps}


def csv_field(value: str) -> str:
    """RFC 4180 quoting: quote a value containing , " CR or LF and double its quotes."""
    if any(ch in value for ch in ',"\r\n'):
        return '"' + value.replace('"', '""') + '"'
    return value


class CsvExporter(DataExporter):
    def __init__(self, columns: list[str], include_header: bool = True) -> None:
        super().__init__(columns)
        self.include_header = include_header

    def header_lines(self, columns: list[str]) -> list[str]:
        return [",".join(csv_field(c) for c in columns)] if self.include_header else []

    def format_row(self, row: list[str]) -> str:
        return ",".join(csv_field(v) for v in row)


def markdown_cell(value: str) -> str:
    """Escape ``|`` as ``\\|`` and turn ``\\n`` into ``<br>`` so a cell cannot break the table."""
    return value.replace("|", "\\|").replace("\n", "<br>")


class MarkdownTableExporter(DataExporter):
    def _line(self, cells: list[str]) -> str:
        return "| " + " | ".join(markdown_cell(c) for c in cells) + " |"

    def header_lines(self, columns: list[str]) -> list[str]:
        return [self._line(columns), "| " + " | ".join("---" for _ in columns) + " |"]

    def format_row(self, row: list[str]) -> str:
        return self._line(row)

    def footer_lines(self, row_count: int) -> list[str]:
        # The blank line ends the table: in GitHub Markdown a text line directly
        # under a table would be read as one more row.
        return ["", f"_{row_count} row{'' if row_count == 1 else 's'}_"]


def create_exporter(fmt: str, columns: list[str]) -> DataExporter:
    if fmt == "csv":
        return CsvExporter(columns)
    if fmt == "csv_no_header":
        return CsvExporter(columns, include_header=False)
    if fmt == "markdown":
        return MarkdownTableExporter(columns)
    raise ValueError(f"unknown export format {fmt!r}")


def templatemethod_cases() -> dict:
    data = [
        ("csv with header", "csv", ["sku", "name", "qty"], [["A1", "Pen", "3"], ["B2", "Ink", "10"]]),
        ("csv quoting of commas, quotes and line breaks", "csv", ["name", "note"],
         [["Smith, Ann", 'said "hi"'], ["plain", "two\nlines"], ["", "trailing space "]]),
        ("csv without header skips the hook", "csv_no_header", ["a", "b"], [["1", "2"]]),
        ("markdown table with footer and escaped pipe", "markdown", ["item", "price"],
         [["Book", "1999"], ["a|b", "5"]]),
        ("markdown with no rows still writes header and footer", "markdown", ["only"], []),
        ("markdown single row uses singular footer", "markdown", ["x", "y"], [["1", "line\nbreak"]]),
        ("row width mismatch fails before anything is written", "csv", ["a", "b"], [["1", "2"], ["3"]]),
        ("unknown format", "xml", ["a"], [["1"]]),
        ("no columns", "csv", [], []),
    ]
    return {"cases": [{"name": n, "format": f, "columns": c, "rows": r,
                       "expected": _attempt(lambda f=f, c=c, r=r: create_exporter(f, c).export(r))}
                      for n, f, c, r in data]}


# --------------------------------------------------------------------------
# Visitor: shopping cart
# --------------------------------------------------------------------------
TAX_PERCENT = {"book": 0, "electronics": 18, "food": 5}


def _ceil_div(a: int, b: int) -> int:
    return (a + b - 1) // b


def item_tax(kind: str, price: int) -> int:
    # Rounded half up per item, in integer maths.
    return (price * TAX_PERCENT[kind] + 50) // 100


def item_shipping(kind: str, weight: int) -> int:
    if kind == "book":
        return 199 if weight <= 500 else 399
    if kind == "electronics":
        return 499 + 100 * _ceil_div(weight, 1000)
    return max(150, 25 * _ceil_div(weight, 100))  # food


def check_item(kind: str, name: str, price: int, weight: int) -> None:
    if kind not in TAX_PERCENT:
        raise ValueError(f"unknown item kind {kind!r}")
    if not name or price < 0 or weight < 0:
        raise ValueError("name must not be empty; price and weight must not be negative")


def visit_cart(items: list[dict]) -> dict:
    for it in items:
        check_item(it["kind"], it["name"], it["price_cents"], it["weight_grams"])
    taxes = [item_tax(it["kind"], it["price_cents"]) for it in items]
    shipping = [item_shipping(it["kind"], it["weight_grams"]) for it in items]
    return {"tax_cents": taxes, "tax_total_cents": sum(taxes),
            "shipping_cents": shipping, "shipping_total_cents": sum(shipping),
            "weight_total_grams": sum(it["weight_grams"] for it in items)}


def visitor_cases() -> dict:
    def item(kind: str, name: str, price: int, weight: int) -> dict:
        return {"kind": kind, "name": name, "price_cents": price, "weight_grams": weight}

    data = [
        ("one of each kind", [item("book", "Dune", 1999, 400), item("electronics", "Headphones", 4999, 250),
                              item("food", "Coffee beans", 1250, 1000)]),
        ("tax rounds half up per item", [item("food", "Gum", 10, 20), item("food", "Mint", 10, 20),
                                         item("electronics", "Cable", 250, 50), item("electronics", "Fuse", 25, 1)]),
        ("shipping weight boundaries", [item("book", "Pamphlet", 500, 500), item("book", "Atlas", 4500, 501),
                                        item("electronics", "Sensor", 1000, 0), item("electronics", "Router", 8999, 1000),
                                        item("electronics", "Monitor", 15999, 1001), item("food", "Tea", 300, 100),
                                        item("food", "Flour", 299, 601)]),
        ("empty cart", []),
        ("free items still ship", [item("book", "Free zine", 0, 50), item("food", "Sample", 0, 0)]),
        ("negative price is rejected", [item("book", "Ok", 100, 100), item("food", "Refund", -1, 100)]),
        ("unknown kind is rejected", [item("toy", "Ball", 500, 200)]),
    ]
    return {"tax_percent": TAX_PERCENT,
            "cases": [{"name": n, "items": i, "expected": _attempt(lambda i=i: visit_cart(i))} for n, i in data]}


# --------------------------------------------------------------------------
# Interpreter: integer arithmetic expressions
# --------------------------------------------------------------------------
MAX_LITERAL = 2**53 - 1
# Parser and tree both recurse; the limits keep a long or deeply nested input from
# overflowing the call stack. The fixtures stay far below them.
MAX_TOKENS = 1000
MAX_NESTING = 100  # parentheses and unary minus, counted together


def tokenize(source: str) -> list[tuple[str, str]]:
    """Tokens are ("num", digits), ("ident", name) or ("op", one of + - * / ( ))."""
    tokens, i = [], 0
    while i < len(source):
        ch = source[i]
        if ch in " \t\r\n":
            i += 1
        elif ch.isascii() and ch.isdigit():
            j = i
            while j < len(source) and source[j].isascii() and source[j].isdigit():
                j += 1
            if int(source[i:j]) > MAX_LITERAL:
                raise ValueError("number literal too large")
            tokens.append(("num", source[i:j]))
            i = j
        elif ch.isascii() and (ch.isalpha() or ch == "_"):
            j = i
            while j < len(source) and source[j].isascii() and (source[j].isalnum() or source[j] == "_"):
                j += 1
            tokens.append(("ident", source[i:j]))
            i = j
        elif ch in "+-*/()":
            tokens.append(("op", ch))
            i += 1
        else:
            raise ValueError(f"unexpected character {ch!r} at {i}")
    return tokens


def trunc_div(a: int, b: int) -> int:
    if b == 0:
        raise ValueError("division by zero")
    q = abs(a) // abs(b)
    return q if (a >= 0) == (b >= 0) else -q


# Expression tree as tuples: ("num", n) ("var", name) ("neg", e) (op, left, right) with op in + - * /
def parse(source: str) -> tuple:
    tokens = tokenize(source)
    if len(tokens) > MAX_TOKENS:
        raise ValueError(f"more than {MAX_TOKENS} tokens")
    pos = nesting = 0

    def peek() -> tuple[str, str] | None:
        return tokens[pos] if pos < len(tokens) else None

    def take() -> tuple[str, str]:
        nonlocal pos
        tok = peek()
        if tok is None:
            raise ValueError("unexpected end of input")
        pos += 1
        return tok

    def nested(rule: Callable[[], tuple]) -> tuple:
        nonlocal nesting
        nesting += 1
        if nesting > MAX_NESTING:
            raise ValueError(f"nested deeper than {MAX_NESTING} levels")
        node = rule()
        nesting -= 1
        return node

    def expr() -> tuple:
        node = term()
        while peek() in (("op", "+"), ("op", "-")):
            node = (take()[1], node, term())
        return node

    def term() -> tuple:
        node = unary()
        while peek() in (("op", "*"), ("op", "/")):
            node = (take()[1], node, unary())
        return node

    def unary() -> tuple:
        if peek() == ("op", "-"):
            take()
            return ("neg", nested(unary))
        return primary()

    def primary() -> tuple:
        kind, text = take()
        if kind == "num":
            return ("num", int(text))
        if kind == "ident":
            return ("var", text)
        if text == "(":
            node = nested(expr)
            if take() != ("op", ")"):
                raise ValueError("expected ')'")
            return node
        raise ValueError(f"unexpected {text!r}")

    tree = expr()
    if peek() is not None:
        raise ValueError(f"unexpected {peek()[1]!r} after the expression")
    return tree


def to_string(node: tuple) -> str:
    if node[0] == "num":
        return str(node[1])
    if node[0] == "var":
        return node[1]
    if node[0] == "neg":
        return f"(-{to_string(node[1])})"
    return f"({to_string(node[1])} {node[0]} {to_string(node[2])})"


def evaluate(node: tuple, variables: dict[str, int]) -> int:
    kind = node[0]
    if kind == "num":
        return node[1]
    if kind == "var":
        if node[1] not in variables:
            raise ValueError(f"unknown variable {node[1]!r}")
        return variables[node[1]]
    if kind == "neg":
        return -evaluate(node[1], variables)
    left, right = evaluate(node[1], variables), evaluate(node[2], variables)
    if kind == "+":
        return left + right
    if kind == "-":
        return left - right
    if kind == "*":
        return left * right
    return trunc_div(left, right)


def interpret(source: str, variables: dict[str, int]) -> Any:
    """``"error"`` for a syntax error; otherwise ``{canonical, value}`` where value may be ``"error"``."""
    try:
        tree = parse(source)
    except ValueError:
        return ERROR
    return {"canonical": to_string(tree), "value": _attempt(lambda: evaluate(tree, variables))}


def interpreter_cases() -> dict:
    data = [
        ("precedence and parentheses", {}, ["1 + 2 * 3", "(1 + 2) * 3", "2 * 3 + 4 * 5", "((7))", "42"]),
        ("left associativity", {}, ["10 - 3 - 2", "100 / 10 / 5", "2 * 3 / 4", "1 - 2 + 3"]),
        ("division truncates toward zero", {"a": -7, "b": 2},
         ["7 / 2", "-7 / 2", "a / b", "7 / -2", "-7 / -2", "0 / 5", "a * b / 3"]),
        ("unary minus", {"x": 5}, ["-x", "--x", "-(x - 8)", "2 - -x", "-2 * -3", "x * -1 + 1"]),
        ("variables from the context", {"price": 1999, "qty": 3, "_tax_rate": 18},
         ["price * qty", "price * qty * _tax_rate / 100", "qty2 + 1", "Price"]),
        ("evaluation errors", {"zero": 0},
         ["1 / 0", "5 / zero", "1 / (2 - 2)", "missing * 0", "0 * (1 / 0)"]),
        ("syntax errors", {},
         ["", "   ", "1 +", "(1 + 2", "1 + 2)", "1 2", "2 $ 3", "* 3", "()", "3 (4)", "9007199254740991",
          "9007199254740992", "1.5"]),
    ]
    return {"cases": [{"name": n, "variables": v, "inputs": s, "expected": [interpret(x, v) for x in s]}
                      for n, v, s in data]}


def extend(files: dict) -> None:
    """Add this group's fixtures as new keys of ``build_designpatterns()``'s dict."""
    for key, payload in (("templatemethod", templatemethod_cases()), ("visitor", visitor_cases()),
                         ("interpreter", interpreter_cases())):
        if key in files:
            raise SystemExit(f"designpatterns_gof3: fixture {key!r} already exists")
        files[key] = payload
