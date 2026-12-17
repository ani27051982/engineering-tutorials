"""Reference implementations for the design-pattern group ``gof1``.

Why this module exists
----------------------
Four Gang-of-Four lessons (Abstract Factory, Bridge, Composite and Flyweight)
are written in six languages, and every language replays the same JSON
fixtures in its regression suite. This module is the single source of truth
for those fixtures: deliberately plain reference implementations, hand-picked
operation scripts, and an :func:`extend` hook that
``tools/generate_fixtures.py`` calls to add the files

* ``designpatterns/fixtures/regression/abstractfactory.json``
* ``designpatterns/fixtures/regression/bridge.json``
* ``designpatterns/fixtures/regression/composite.json``
* ``designpatterns/fixtures/regression/flyweight.json``

The exact behaviour (names, tie-breaks, error cases) is written down in
``designpatterns/contracts/gof1.md``. If that document and this module ever
disagree, the generated fixtures win and the disagreement is a bug.

Every fixture is a list of named operation scripts:
``{"name", ..., "ops": [[op, *args], ...], "expected": [...]}`` where
``expected[i]`` is the result of ``ops[i]``, ``None``/``null`` means "returns
nothing" and ``"error"`` means "must fail and change nothing".

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

ERROR = "error"

# Exceptions that mean "this operation must fail" in the fixtures. Anything
# else is a bug in the reference and is allowed to crash the generator.
_EXPECTED_FAILURES = (KeyError, ValueError)


def _run(ops: list[list], apply) -> list:
    """Apply each op with ``apply(op)``; expected failures become ``"error"``."""
    out = []
    for op in ops:
        try:
            out.append(apply(op))
        except _EXPECTED_FAILURES:
            out.append(ERROR)
    return out


# --------------------------------------------------------------------------
# Abstract Factory: a themed widget kit
# --------------------------------------------------------------------------
THEMES = {"light": "Light", "dark": "Dark"}


def _theme(name: str) -> str:
    """Normalise a theme name (trim, lower case); unknown or blank is an error."""
    key = name.strip().lower()
    if key not in THEMES:
        raise KeyError(name)
    return key


def _label(label: str) -> str:
    if not label.strip():
        raise ValueError("blank label")
    return label


def _button(theme: str, label: str) -> str:
    return f"[{THEMES[theme]} Button: {_label(label)}]"


def _checkbox(theme: str, label: str, checked: bool) -> str:
    return f"[{THEMES[theme]} Checkbox: {'x' if checked else '_'} {_label(label)}]"


def _login_dialog(theme: str) -> list[str]:
    # One factory builds every widget of the dialog, so the themes cannot mix.
    return [_checkbox(theme, "Remember me", False), _button(theme, "Log in"), _button(theme, "Cancel")]


def abstractfactory_cases() -> dict:
    def apply(op):
        kind, theme_name, *args = op
        theme = _theme(theme_name)
        if kind == "factory":
            return theme
        if kind == "button":
            return _button(theme, args[0])
        if kind == "checkbox":
            return _checkbox(theme, args[0], args[1])
        if kind == "dialog":
            return _login_dialog(theme)
        raise AssertionError(kind)

    scripts = [
        ("light family", [["factory", "light"], ["button", "light", "OK"], ["checkbox", "light", "Remember me", True],
                          ["checkbox", "light", "Subscribe", False]]),
        ("dark family", [["factory", "dark"], ["button", "dark", "OK"], ["checkbox", "dark", "Remember me", True],
                         ["checkbox", "dark", "Subscribe", False]]),
        ("theme names are trimmed and case-insensitive", [["factory", "Dark"], ["factory", "  light "],
                                                         ["button", "LIGHT", "Save"]]),
        ("unknown or blank theme is an error", [["factory", "blue"], ["factory", ""], ["factory", "   "],
                                               ["button", "neon", "OK"], ["dialog", "sepia"]]),
        ("blank labels are errors", [["button", "light", ""], ["checkbox", "dark", "   ", True],
                                     ["button", "dark", " Go "]]),
        ("login dialog never mixes themes", [["dialog", "light"], ["dialog", "dark"]]),
    ]
    return {"themes": sorted(THEMES), "cases": [{"name": n, "ops": o, "expected": _run(o, apply)} for n, o in scripts]}


# --------------------------------------------------------------------------
# Bridge: remotes (abstraction) over devices (implementation)
# --------------------------------------------------------------------------
DEVICES = {
    # name: (display name, starting volume, channel count)
    "tv": ("Tv", 30, 99),
    "radio": ("Radio", 20, 5),
}
VOLUME_STEP = 10


class _Device:
    def __init__(self, kind: str) -> None:
        if kind not in DEVICES:
            raise KeyError(kind)
        self.name, self.volume, self.max_channel = DEVICES[kind]
        self.on, self.channel = False, 1

    def set_volume(self, volume: int) -> None:
        # The device owns the physical range, so it clamps; remotes never check.
        self.volume = max(0, min(100, volume))

    def set_channel(self, channel: int) -> None:
        if not 1 <= channel <= self.max_channel:
            raise ValueError(channel)
        self.channel = channel

    def status(self) -> str:
        power = "on" if self.on else "off"
        return f"{self.name}: {power}, volume {self.volume}, channel {self.channel}"


class _Remote:
    def __init__(self, device: _Device, advanced: bool) -> None:
        self.device, self.advanced = device, advanced

    def press(self, op: list) -> str:
        d = self.device
        button = op[0]
        if button in ("mute", "tune") and not self.advanced:
            raise KeyError(button)  # the basic remote has no such button
        if button == "power":
            d.on = not d.on
        elif not d.on:
            pass  # every button but power is ignored while the device is off
        elif button == "volume_up":
            d.set_volume(d.volume + VOLUME_STEP)
        elif button == "volume_down":
            d.set_volume(d.volume - VOLUME_STEP)
        elif button == "channel_up":
            d.set_channel(d.channel % d.max_channel + 1)
        elif button == "channel_down":
            d.set_channel((d.channel - 2) % d.max_channel + 1)
        elif button == "mute":
            d.set_volume(0)
        elif button == "tune":
            d.set_channel(op[1])
        else:
            raise AssertionError(button)
        return d.status()


def bridge_cases() -> dict:
    def case(name, device, remote, ops):
        r = _Remote(_Device(device), remote == "advanced")
        return {"name": name, "device": device, "remote": remote, "ops": ops, "expected": _run(ops, r.press)}

    p = [["power"]]
    up, down = [["volume_up"]], [["volume_down"]]
    return {
        "devices": {k: {"name": v[0], "volume": v[1], "channels": v[2]} for k, v in DEVICES.items()},
        "volume_step": VOLUME_STEP,
        "cases": [
            case("basic remote drives a tv", "tv", "basic",
                 p + up + up + [["channel_up"], ["channel_up"], ["channel_down"]] + down + p),
            case("same basic remote drives a radio", "radio", "basic",
                 p + up + [["channel_up"], ["channel_down"], ["channel_down"]] + p),
            case("buttons are ignored while the device is off", "tv", "advanced",
                 up + [["channel_up"], ["mute"], ["tune", 500]] + p + [["channel_up"]]),
            case("volume is clamped to 0..100", "radio", "advanced", p + down + down + down + up * 11),
            case("channels wrap around at both ends", "radio", "advanced",
                 p + [["channel_down"], ["channel_up"], ["tune", 4], ["channel_up"], ["channel_up"]]),
            case("advanced remote mutes and tunes to a valid channel", "tv", "advanced",
                 p + [["mute"], ["tune", 42], ["tune", 0], ["tune", 100], ["tune", 99], ["channel_up"]] + up),
            case("basic remote has no mute or tune button", "tv", "basic",
                 p + [["mute"], ["tune", 5]] + up),
        ],
    }


# --------------------------------------------------------------------------
# Composite: files and directories
# --------------------------------------------------------------------------
class _File:
    def __init__(self, name: str, size: int) -> None:
        self.name, self.size_bytes = _node_name(name), size
        if size < 0:
            raise ValueError(size)
        self.attached = False

    def size(self) -> int:
        return self.size_bytes

    def file_count(self) -> int:
        return 1

    def find(self, ext: str, prefix: str = "") -> list[str]:
        return [prefix + self.name] if _extension(self.name) == ext else []

    def listing(self, depth: int = 0) -> list[str]:
        return [f"{'  ' * depth}{self.name} ({self.size_bytes} B)"]

    def contains(self, node) -> bool:
        return node is self

    def add(self, child) -> None:
        raise ValueError("a file cannot have children")


class _Directory:
    def __init__(self, name: str) -> None:
        self.name, self.children, self.attached = _node_name(name), [], False

    def sorted_children(self) -> list:
        # Ordinal (code point) order, never locale order, so every language agrees.
        return sorted(self.children, key=lambda c: c.name)

    def size(self) -> int:
        return sum(c.size() for c in self.children)

    def file_count(self) -> int:
        return sum(c.file_count() for c in self.children)

    def find(self, ext: str, prefix: str = "") -> list[str]:
        here = prefix + self.name + "/"
        return [p for c in self.sorted_children() for p in c.find(ext, here)]

    def listing(self, depth: int = 0) -> list[str]:
        lines = [f"{'  ' * depth}{self.name}/ ({self.size()} B)"]
        for c in self.sorted_children():
            lines.extend(c.listing(depth + 1))
        return lines

    def contains(self, node) -> bool:
        return node is self or any(c.contains(node) for c in self.children)

    def add(self, child) -> None:
        # Check order matters for which error a caller sees, not for the outcome:
        # every failed add leaves the tree unchanged.
        if child.contains(self):
            raise ValueError("a directory cannot contain itself")
        if child.attached:
            raise ValueError("node already has a parent")
        if any(c.name == child.name for c in self.children):
            raise ValueError("duplicate name")
        self.children.append(child)
        child.attached = True


def _node_name(name: str) -> str:
    if not name.strip() or "/" in name:
        raise ValueError(f"bad name {name!r}")
    return name


def _extension(name: str) -> str | None:
    """Text after the last dot; a name without a dot (or only a leading dot) has none."""
    dot = name.rfind(".")
    return name[dot + 1:] if dot > 0 else None


def composite_cases() -> dict:
    def run(ops):
        nodes: dict = {}

        def apply(op):
            kind, *args = op
            if kind == "dir":
                nodes[args[0]] = _Directory(args[0])
                return None
            if kind == "file":
                nodes[args[0]] = _File(args[0], args[1])
                return None
            if kind == "add":
                nodes[args[0]].add(nodes[args[1]])
                return None
            node = nodes[args[0]]
            if kind == "size":
                return node.size()
            if kind == "file_count":
                return node.file_count()
            if kind == "find":
                return node.find(args[1])
            if kind == "listing":
                return node.listing()
            raise AssertionError(kind)

        return _run(ops, apply)

    scripts = [
        ("sizes and counts roll up", [
            ["dir", "root"], ["dir", "docs"], ["dir", "empty"], ["file", "a.txt", 40], ["file", "b.md", 60],
            ["file", "c.txt", 5], ["add", "docs", "a.txt"], ["add", "docs", "b.md"], ["add", "root", "docs"],
            ["add", "root", "c.txt"], ["add", "root", "empty"], ["size", "root"], ["size", "docs"],
            ["size", "empty"], ["size", "c.txt"], ["file_count", "root"], ["file_count", "empty"],
            ["file_count", "a.txt"]]),
        ("listing is sorted by name and indented", [
            ["dir", "project"], ["dir", "src"], ["dir", "Build"], ["file", "main.go", 120], ["file", "util.go", 30],
            ["file", "README", 7], ["file", "app.bin", 2048], ["add", "src", "util.go"], ["add", "src", "main.go"],
            ["add", "Build", "app.bin"], ["add", "project", "src"], ["add", "project", "README"],
            ["add", "project", "Build"], ["listing", "project"], ["listing", "src"], ["listing", "README"]]),
        ("find by extension", [
            ["dir", "home"], ["dir", "notes"], ["file", "todo.txt", 1], ["file", "notes.txt.bak", 2],
            ["file", "archive.tar.gz", 3], ["file", "Makefile", 4], ["file", "plan.txt", 5], ["file", ".txt", 6],
            ["add", "notes", "todo.txt"], ["add", "notes", "notes.txt.bak"], ["add", "home", "notes"],
            ["add", "home", "archive.tar.gz"], ["add", "home", "Makefile"], ["add", "home", "plan.txt"],
            ["add", "home", ".txt"], ["find", "home", "txt"], ["find", "home", "gz"], ["find", "home", "tar"],
            ["find", "home", "bak"], ["find", "notes", "txt"], ["find", "plan.txt", "txt"], ["find", "home", "md"]]),
        ("adding a child to a file is an error", [
            ["file", "a.txt", 1], ["file", "b.txt", 2], ["dir", "d"], ["add", "a.txt", "b.txt"], ["add", "a.txt", "d"],
            ["add", "d", "b.txt"], ["size", "a.txt"], ["file_count", "d"]]),
        ("a directory cannot contain itself", [
            ["dir", "a"], ["dir", "b"], ["dir", "c"], ["add", "a", "a"], ["add", "a", "b"], ["add", "b", "c"],
            ["add", "b", "a"], ["add", "c", "a"], ["add", "c", "c"], ["listing", "a"]]),
        ("one parent per node, unique names, valid sizes", [
            ["dir", "x"], ["dir", "y"], ["file", "f.txt", 10], ["file", "f.txt", -1], ["file", "", 3],
            ["file", "a/b", 3], ["dir", "  "], ["add", "x", "f.txt"], ["add", "y", "f.txt"], ["file", "f.txt", 99],
            ["add", "x", "f.txt"], ["file", "zero", 0], ["add", "y", "zero"], ["size", "x"], ["size", "y"],
            ["listing", "x"]]),
    ]
    return {"cases": [{"name": n, "ops": o, "expected": run(o)} for n, o in scripts]}


# --------------------------------------------------------------------------
# Flyweight: a forest that shares tree types
# --------------------------------------------------------------------------
COORDINATE_BYTES = 16  # x and y, 8 bytes each
REFERENCE_BYTES = 8  # one pointer to the shared TreeType


def _field(value: str) -> str:
    if not value.strip():
        raise ValueError("blank field")
    return value


def flyweight_cases() -> dict:
    def run(ops):
        types: dict[tuple[str, str, str], tuple[str, str, str]] = {}
        trees: list[tuple[int, int, tuple[str, str, str]]] = []

        def intrinsic(t):
            return sum(len(part) for part in t)

        def apply(op):
            kind, *args = op
            if kind == "plant":
                x, y, name, color, texture = args
                # Validate before touching the cache, so a rejected plant leaves no type behind.
                key = (_field(name), _field(color), _field(texture))
                types.setdefault(key, key)  # a tuple key: fields can never run together
                trees.append((x, y, types[key]))
                return None
            if kind == "tree_count":
                return len(trees)
            if kind == "type_count":
                return len(types)
            if kind == "draw":
                return [f"{t[0]} [{t[1]}, {t[2]}] at ({x}, {y})" for x, y, t in trees]
            if kind == "memory":
                with_fw = len(trees) * (COORDINATE_BYTES + REFERENCE_BYTES) + sum(intrinsic(t) for t in types)
                without = sum(COORDINATE_BYTES + intrinsic(t) for _, _, t in trees)
                return [with_fw, without, without - with_fw]
            raise AssertionError(kind)

        return _run(ops, apply)

    oak = ["Oak", "green", "rough"]
    scripts = [
        ("one type shared by many trees", [["plant", 1, 2, *oak], ["plant", 5, 5, *oak], ["plant", -3, 0, *oak],
                                           ["tree_count"], ["type_count"], ["draw"]]),
        ("every intrinsic field is part of the key", [
            ["plant", 0, 0, *oak], ["plant", 1, 0, "Oak", "green", "smooth"], ["plant", 2, 0, "Oak", "red", "rough"],
            ["plant", 3, 0, "Pine", "green", "rough"], ["plant", 4, 0, *oak], ["type_count"], ["tree_count"],
            ["draw"]]),
        ("fields are never run together into one key", [
            ["plant", 0, 0, "ab", "c", "d"], ["plant", 0, 1, "a", "bc", "d"], ["plant", 0, 2, "a", "b", "cd"],
            ["type_count"], ["draw"]]),
        ("blank fields are rejected and nothing is planted", [
            ["plant", 0, 0, "", "green", "rough"], ["plant", 0, 0, "Oak", "  ", "rough"],
            ["plant", 0, 0, "Oak", "green", ""], ["tree_count"], ["type_count"], ["draw"], ["memory"]]),
        ("sharing pays off only once trees share a type", [
            ["plant", 0, 0, *oak], ["memory"], ["plant", 1, 1, *oak], ["memory"], ["plant", 2, 2, *oak],
            ["plant", 3, 3, *oak], ["plant", 4, 4, *oak], ["memory"], ["plant", 9, 9, "Birch", "white", "papery"],
            ["memory"], ["tree_count"], ["type_count"]]),
    ]
    return {"coordinate_bytes": COORDINATE_BYTES, "reference_bytes": REFERENCE_BYTES,
            "cases": [{"name": n, "ops": o, "expected": run(o)} for n, o in scripts]}


def extend(files: dict) -> None:
    """Add the four gof1 fixture files (new keys only; existing files are never touched)."""
    new = {
        "abstractfactory": abstractfactory_cases(),
        "bridge": bridge_cases(),
        "composite": composite_cases(),
        "flyweight": flyweight_cases(),
    }
    for key, payload in new.items():
        if key in files:
            raise SystemExit(f"reference.designpatterns_gof1: fixture {key!r} already exists")
        files[key] = payload
