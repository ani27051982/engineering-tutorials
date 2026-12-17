"""Reference implementations for the second group of Gang-of-Four lessons.

Patterns (all behavioral): ``chainofresponsibility``, ``iterator``,
``mediator`` and ``memento``. The exact behaviour, names and error cases are
written down in ``designpatterns/contracts/gof2.md``; when the contract and
the generated fixture disagree, the fixture wins.

``tools/generate_fixtures.py`` imports this module and calls
:func:`extend`, which adds one key per pattern. The implementations here are
deliberately plain (no pattern machinery at all) so they are easy to audit:
the six language lessons show the patterns, this file only states the
expected results.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

ERROR = "error"
REJECTED = "rejected"

# --------------------------------------------------------------------------
# chainofresponsibility: expense approval
# --------------------------------------------------------------------------
# Ordered from the first handler in the chain to the last. A handler approves
# an amount up to and including its limit.
APPROVAL_LIMITS = [("TeamLead", 100_000), ("Manager", 500_000), ("Director", 2_000_000)]


def approve(amount_cents: int):
    """Return ``{"approved_by", "path"}`` or ``"error"`` for a negative amount."""
    if amount_cents < 0:
        return ERROR
    path = []
    for name, limit in APPROVAL_LIMITS:
        path.append(name)
        if amount_cents <= limit:
            return {"approved_by": name, "path": path}
    return {"approved_by": REJECTED, "path": path}


def chain_cases() -> dict:
    data = [
        ("zero amount is approved by the team lead", 0),
        ("exactly the team lead limit stays with the team lead", 100_000),
        ("one cent over the team lead limit goes to the manager", 100_001),
        ("one cent over the manager limit goes to the director", 500_001),
        ("over every limit is rejected after the whole chain", 2_000_001),
        ("negative amount is an error", -1),
    ]
    return {
        "limits": {name: limit for name, limit in APPROVAL_LIMITS},
        "order": [name for name, _ in APPROVAL_LIMITS],
        "cases": [{"name": n, "inputs": {"amount_cents": a}, "expected": approve(a)} for n, a in data],
    }


# --------------------------------------------------------------------------
# iterator: playlist iterators and a lazily paged API
# --------------------------------------------------------------------------
def run_iterator(songs, iterator, ops):
    """Apply ``has_next`` / ``next`` / ``drain`` / ``fetches`` to one iterator.

    ``iterator`` is ``{"kind": "forward" | "reverse"}``,
    ``{"kind": "genre", "genre": g}`` or ``{"kind": "paged", "page_size": k}``.
    """
    kind = iterator["kind"]
    if kind == "forward":
        items = [s["title"] for s in songs]
    elif kind == "reverse":
        items = [s["title"] for s in reversed(songs)]
    elif kind == "genre":
        items = [s["title"] for s in songs if s["genre"] == iterator["genre"]]
    elif kind == "paged":
        items = [s["title"] for s in songs]
    else:
        raise ValueError(kind)

    page_size = iterator.get("page_size", 0)
    pos = 0  # index of the next item to return
    pages_loaded = 0  # paged only: pages fetched so far (page i holds items [i*k, (i+1)*k))
    has_more = True  # paged only: whether the last fetched page said more pages exist

    def ensure_loaded() -> None:
        # The paged iterator fetches the page that holds `pos` only when it
        # needs it, and never fetches past a page that said has_more=False.
        nonlocal pages_loaded, has_more
        if kind != "paged":
            return
        while pos >= pages_loaded * page_size and has_more:
            pages_loaded += 1
            has_more = pages_loaded * page_size < len(items)

    def has_next() -> bool:
        ensure_loaded()
        return pos < len(items)

    out = []
    for op in ops:
        name = op[0]
        if name == "has_next":
            out.append(has_next())
        elif name == "next":
            if has_next():
                out.append(items[pos])
                pos += 1
            else:
                out.append(ERROR)
        elif name == "drain":
            rest = []
            while has_next():
                rest.append(items[pos])
                pos += 1
            out.append(rest)
        elif name == "fetches":
            out.append(pages_loaded)
        else:
            raise ValueError(name)
    return out


def iterator_cases() -> dict:
    def song(title, genre):
        return {"title": title, "genre": genre}

    mixed = [song("Blue Train", "jazz"), song("Paranoid", "rock"), song("So What", "jazz"),
             song("Clair de Lune", "classical"), song("Back in Black", "rock")]
    five = [song(f"Track {i}", "pop") for i in range(1, 6)]
    four = [song(f"Track {i}", "pop") for i in range(1, 5)]
    scripts = [
        ("forward visits songs in insertion order", mixed, {"kind": "forward"},
         [["has_next"], ["next"], ["next"], ["drain"], ["has_next"], ["next"]]),
        ("reverse visits songs from last to first", mixed, {"kind": "reverse"},
         [["next"], ["drain"], ["has_next"], ["next"]]),
        ("genre filter skips other genres and has_next never advances", mixed, {"kind": "genre", "genre": "rock"},
         [["has_next"], ["has_next"], ["next"], ["has_next"], ["next"], ["has_next"], ["next"]]),
        ("paged iterator fetches pages lazily", five, {"kind": "paged", "page_size": 2},
         [["fetches"], ["has_next"], ["fetches"], ["next"], ["next"], ["fetches"], ["has_next"], ["fetches"],
          ["drain"], ["fetches"], ["next"], ["fetches"]]),
        ("paged iterator does not fetch past the last full page", four, {"kind": "paged", "page_size": 2},
         [["drain"], ["fetches"], ["has_next"], ["fetches"]]),
        ("paged iterator over an empty playlist fetches one page", [], {"kind": "paged", "page_size": 3},
         [["fetches"], ["has_next"], ["fetches"], ["next"], ["fetches"]]),
    ]
    return {"cases": [{"name": n, "songs": s, "iterator": it, "ops": o, "expected": run_iterator(s, it, o)}
                      for n, s, it, o in scripts]}


# --------------------------------------------------------------------------
# mediator: chat room
# --------------------------------------------------------------------------
def run_chat(ops):
    """Return ``{"results": [...], "logs": {user: [messages]}}``."""
    members = []  # join order; delivery follows it
    logs = {}
    results = []

    def log_of(name):
        return logs.setdefault(name, [])

    for op in ops:
        kind = op[0]
        if kind == "join":
            log_of(op[1])
            if op[1] in members:
                results.append(ERROR)
            else:
                members.append(op[1])
                results.append(None)
        elif kind == "leave":
            log_of(op[1])
            if op[1] in members:
                members.remove(op[1])
                results.append(None)
            else:
                results.append(ERROR)
        elif kind == "send":
            sender, text = op[1], op[2]
            log_of(sender)
            if sender not in members:
                results.append(ERROR)
                continue
            delivered = 0
            for m in members:
                if m != sender:
                    log_of(m).append(f"{sender}: {text}")
                    delivered += 1
            results.append(delivered)
        elif kind == "send_to":
            sender, recipient, text = op[1], op[2], op[3]
            log_of(sender)
            log_of(recipient)
            if sender not in members or recipient not in members or sender == recipient:
                results.append(ERROR)
                continue
            log_of(recipient).append(f"{sender} (direct): {text}")
            results.append(None)
        else:
            raise ValueError(kind)
    return {"results": results, "logs": logs}


def mediator_cases() -> dict:
    scripts = [
        ("broadcast reaches everyone except the sender",
         [["join", "alice"], ["join", "bob"], ["join", "carol"], ["send", "alice", "hi all"],
          ["send", "bob", "hello"]]),
        ("direct message reaches only the recipient",
         [["join", "alice"], ["join", "bob"], ["join", "carol"], ["send_to", "alice", "bob", "psst"],
          ["send_to", "bob", "alice", "what?"]]),
        ("a user who left stops receiving and cannot send",
         [["join", "alice"], ["join", "bob"], ["send", "alice", "before"], ["leave", "bob"],
          ["send", "alice", "after"], ["send", "bob", "anyone?"], ["send_to", "alice", "bob", "still there?"],
          ["leave", "bob"]]),
        ("messages from outsiders and to absent users are rejected",
         [["join", "alice"], ["send", "mallory", "spam"], ["send_to", "mallory", "alice", "spam"],
          ["send_to", "alice", "dave", "are you here?"], ["send_to", "alice", "alice", "note to self"],
          ["join", "dave"], ["send_to", "alice", "dave", "welcome"]]),
        ("joining twice is rejected and a rejoined user receives again",
         [["join", "alice"], ["join", "alice"], ["join", "bob"], ["leave", "alice"], ["send", "bob", "gone"],
          ["join", "alice"], ["send", "bob", "back"]]),
        ("a lone sender reaches nobody",
         [["join", "alice"], ["send", "alice", "echo?"]]),
    ]
    return {"cases": [{"name": n, "ops": o, "expected": run_chat(o)} for n, o in scripts]}


# --------------------------------------------------------------------------
# memento: editor snapshots with a bounded undo history
# --------------------------------------------------------------------------
def run_editor(max_history, ops):
    text, cursor, stack, out = "", 0, [], []
    for op in ops:
        kind = op[0]
        if kind == "type":
            text = text[:cursor] + op[1] + text[cursor:]
            cursor += len(op[1])
            out.append(None)
        elif kind == "move":
            if 0 <= op[1] <= len(text):
                cursor = op[1]
                out.append(None)
            else:
                out.append(ERROR)
        elif kind == "backspace":
            if op[1] < 0:
                out.append(ERROR)
                continue
            start = max(0, cursor - op[1])
            text = text[:start] + text[cursor:]
            cursor = start
            out.append(None)
        elif kind == "save":
            stack.append((text, cursor))
            if len(stack) > max_history:
                stack.pop(0)  # the oldest snapshot is dropped, never the newest
            out.append(len(stack))
        elif kind == "undo":
            if stack:
                text, cursor = stack.pop()
                out.append(None)
            else:
                out.append(ERROR)
        elif kind == "text":
            out.append(text)
        elif kind == "cursor":
            out.append(cursor)
        elif kind == "history_size":
            out.append(len(stack))
        else:
            raise ValueError(kind)
    return out


def memento_cases() -> dict:
    scripts = [
        ("undo restores text and cursor", 10,
         [["type", "Hello"], ["save"], ["type", " World"], ["text"], ["undo"], ["text"], ["cursor"],
          ["history_size"]]),
        ("undo with nothing saved is an error and changes nothing", 10,
         [["type", "abc"], ["undo"], ["text"], ["cursor"]]),
        ("history drops the oldest snapshot when full", 2,
         [["type", "a"], ["save"], ["type", "b"], ["save"], ["type", "c"], ["save"], ["type", "d"],
          ["undo"], ["text"], ["undo"], ["text"], ["undo"], ["text"]]),
        ("typing and backspace work at the cursor", 10,
         [["type", "held"], ["move", 2], ["type", "LLO WOR"], ["text"], ["cursor"], ["backspace", 3], ["text"],
          ["cursor"], ["backspace", 50], ["text"], ["cursor"], ["move", 99], ["move", -1], ["backspace", -1],
          ["cursor"]]),
        ("a snapshot is not changed by later edits", 10,
         [["type", "draft"], ["save"], ["move", 0], ["type", ">> "], ["save"], ["backspace", 3], ["type", "x"],
          ["undo"], ["text"], ["cursor"], ["undo"], ["text"], ["cursor"], ["undo"]]),
        ("restoring pops the snapshot so each undo goes further back", 3,
         [["save"], ["type", "one"], ["save"], ["type", " two"], ["history_size"], ["undo"], ["history_size"],
          ["undo"], ["text"], ["cursor"], ["history_size"]]),
    ]
    return {"cases": [{"name": n, "max_history": m, "ops": o, "expected": run_editor(m, o)} for n, m, o in scripts]}


def extend(files: dict) -> None:
    """Add this group's fixture payloads (one new key per pattern)."""
    for key, build in (("chainofresponsibility", chain_cases), ("iterator", iterator_cases),
                       ("mediator", mediator_cases), ("memento", memento_cases)):
        if key in files:
            raise SystemExit(f"designpatterns_gof2: fixture {key!r} already exists")
        files[key] = build()
