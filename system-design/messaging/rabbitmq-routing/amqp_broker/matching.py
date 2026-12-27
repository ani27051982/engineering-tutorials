"""Topic routing: a trie of binding words against a naive list of regular expressions.

A topic exchange routes on dot-separated words. In a binding key ``*``
matches exactly one word and ``#`` matches zero or more words:

* ``orders.*.created`` matches ``orders.eu.created``, not ``orders.created``;
* ``orders.#`` matches ``orders``, ``orders.eu`` and ``orders.eu.created``;
* ``#`` matches everything, ``#.error`` every key that ends in ``error``.

The naive matcher turns each binding into a regular expression and tests all
of them for every message: the work per message grows with the number of
bindings. The trie stores bindings word by word, so a message walks only the
branches its words (and the ``*`` and ``#`` branches) allow; the work grows
with the length of the key and the number of wildcards on its path, not with
the number of bindings. RabbitMQ's topic exchange also routes with a trie of
binding words.

Both matchers count their work (regex evaluations, trie node visits) so the
comparison in the golden files is deterministic; ``make load-test`` also
times them on the real machine.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
import re
import time
from dataclasses import dataclass, field


def words(key: str) -> list[str]:
    """Split a routing or binding key into words (``""`` is one empty word, as in AMQP)."""
    return key.split(".")


def validate_binding_key(key: str) -> None:
    """Refuse keys that are not a dot-separated list of words (``*`` and ``#`` only as whole words)."""
    for w in words(key):
        if w not in ("*", "#") and ("*" in w or "#" in w):
            raise ValueError(f"wildcards must be whole words: {key!r}")


@dataclass(eq=False)
class _Node:
    is_hash: bool = False  # reached by '#': it may take any number of further words
    children: dict[str, "_Node"] = field(default_factory=dict)
    destinations: dict[str, int] = field(default_factory=dict)  # destination -> number of bindings


class TopicTrie:
    """Bindings stored word by word. ``match`` returns destinations in first-bound order."""

    def __init__(self) -> None:
        """Create an empty trie."""
        self.root = _Node()
        self.order: dict[str, int] = {}  # destination -> first bind index, for deterministic output
        self._binds = 0
        self.visits = 0  # node visits of the last match (work counter)
        self.total_visits = 0

    def add(self, binding_key: str, destination: str) -> None:
        """Bind ``destination`` with ``binding_key`` (binding the same pair twice is a no-op)."""
        validate_binding_key(binding_key)
        node = self.root
        for w in words(binding_key):
            node = node.children.setdefault(w, _Node(w == "#"))
        if destination not in node.destinations:
            node.destinations[destination] = 1
            self._binds += 1
            self.order.setdefault(destination, len(self.order))

    def remove(self, binding_key: str, destination: str) -> bool:
        """Remove one binding; prunes empty branches. Returns whether it existed."""
        path = [self.root]
        for w in words(binding_key):
            nxt = path[-1].children.get(w)
            if nxt is None:
                return False
            path.append(nxt)
        if path[-1].destinations.pop(destination, None) is None:
            return False
        self._binds -= 1
        for i in range(len(path) - 1, 0, -1):
            node = path[i]
            if node.children or node.destinations:
                break
            parent = path[i - 1]
            for k, v in list(parent.children.items()):
                if v is node:
                    del parent.children[k]
        return True

    def __len__(self) -> int:
        return self._binds

    def node_count(self) -> int:
        """Number of trie nodes (memory grows with this, not with the number of messages)."""
        stack, n = [self.root], 0
        while stack:
            node = stack.pop()
            n += 1
            stack.extend(node.children.values())
        return n

    def match(self, routing_key: str) -> list[str]:
        """Destinations whose binding matches ``routing_key``, each once."""
        ws = words(routing_key)
        out: dict[str, None] = {}
        # (node, position) pairs are visited once: two '#' in a row would otherwise explode. A '#' takes
        # one word per step, so each visit adds at most four pairs. A list instead of recursion: a key
        # may have more words than Python allows nested calls.
        seen: set[tuple[int, int]] = set()
        todo = [(self.root, 0)]
        while todo:
            node, i = todo.pop()
            state = (id(node), i)
            if state in seen:
                continue
            seen.add(state)
            children = node.children
            hash_child = children.get("#")
            if hash_child is not None:  # '#' may match zero words
                todo.append((hash_child, i))
            if i == len(ws):
                out.update(dict.fromkeys(node.destinations))
                continue
            if node.is_hash:  # or one more
                todo.append((node, i + 1))
            literal = children.get(ws[i])
            if literal is not None:
                todo.append((literal, i + 1))
            star = children.get("*")
            if star is not None:
                todo.append((star, i + 1))
        self.visits = len(seen)
        self.total_visits += self.visits
        return sorted(out, key=lambda d: self.order.get(d, 0))


def binding_regex(binding_key: str) -> re.Pattern[str]:
    """The regular expression of a binding, matched against ``"." + routing_key``.

    Prefixing every word with a dot lets ``#`` be ``(?:\\.[^.]*)*`` (zero or
    more words) without special cases at the start or the end.
    """
    validate_binding_key(binding_key)
    parts = []
    for w in words(binding_key):
        if w == "*":
            parts.append(r"\.[^.]*")
        elif w == "#":
            parts.append(r"(?:\.[^.]*)*")
        else:
            parts.append(r"\." + re.escape(w))
    return re.compile("".join(parts))


class RegexTopicMatcher:
    """The naive matcher: one compiled regex per binding, all tested for every message."""

    def __init__(self) -> None:
        """Create an empty matcher."""
        self.bindings: list[tuple[str, str, re.Pattern[str]]] = []
        self.order: dict[str, int] = {}
        self.evaluations = 0  # regex evaluations of the last match
        self.total_evaluations = 0

    def add(self, binding_key: str, destination: str) -> None:
        """Bind ``destination`` with ``binding_key``."""
        if any(b == binding_key and d == destination for b, d, _ in self.bindings):
            return
        self.bindings.append((binding_key, destination, binding_regex(binding_key)))
        self.order.setdefault(destination, len(self.order))

    def __len__(self) -> int:
        return len(self.bindings)

    def match(self, routing_key: str) -> list[str]:
        """Destinations whose binding matches ``routing_key``, each once."""
        subject = "." + routing_key
        out: dict[str, None] = {}
        for _, destination, rx in self.bindings:
            if rx.fullmatch(subject):
                out[destination] = None
        self.evaluations = len(self.bindings)
        self.total_evaluations += self.evaluations
        return sorted(out, key=lambda d: self.order.get(d, 0))


# ---------------------------------------------------------------------------
# A realistic binding set and the comparison used by the golden file and the load test
# ---------------------------------------------------------------------------
SERVICES = ("orders", "payments", "shipping", "inventory", "users", "billing", "search", "audit")
REGIONS = ("eu", "us", "ap", "sa")
EVENTS = ("created", "updated", "cancelled", "paid", "failed", "shipped", "refunded", "deleted")


def make_bindings(n: int, seed: int = 11) -> list[tuple[str, str]]:
    """``n`` (binding key, queue) pairs shaped like a busy event bus.

    Keys look like ``<service>.<region>.<entity-id>.<event>``; bindings mix
    exact keys, ``*`` for one level and ``#`` for "everything below". Most
    bindings are specific (one tenant's queue for one entity), which is what
    makes the number of bindings grow.
    """
    rng = random.Random(seed)
    out = []
    for i in range(n):
        s, r, e = rng.choice(SERVICES), rng.choice(REGIONS), rng.choice(EVENTS)
        entity = f"e{rng.randrange(max(1, n // 4))}"
        shape = rng.random()
        if shape < 0.70:
            key = f"{s}.{r}.{entity}.{e}"
        elif shape < 0.85:
            key = f"{s}.{r}.*.{e}"
        elif shape < 0.95:
            key = f"{s}.*.{entity}.#"
        elif shape < 0.99:
            key = f"{s}.{r}.#"
        else:
            key = f"#.{e}"
        out.append((key, f"q{i % 512:03d}"))
    return out


def make_keys(n: int, bindings: int, seed: int = 12) -> list[str]:
    """``n`` routing keys of the same shape as :func:`make_bindings`."""
    rng = random.Random(seed)
    return [f"{rng.choice(SERVICES)}.{rng.choice(REGIONS)}.e{rng.randrange(max(1, bindings // 4))}."
            f"{rng.choice(EVENTS)}" for _ in range(n)]


def compare(binding_counts=(100, 1_000, 10_000), messages: int = 2_000, timed: bool = False) -> list[dict]:
    """Route the same keys through both matchers; deterministic work counts (and wall time if ``timed``)."""
    rows = []
    for n in binding_counts:
        trie, naive = TopicTrie(), RegexTopicMatcher()
        for key, queue in make_bindings(n):
            trie.add(key, queue)
            naive.add(key, queue)
        keys = make_keys(messages, n)
        mismatches = 0
        visits, matched = [], 0
        t_trie = t_regex = 0.0
        for k in keys:
            t0 = time.perf_counter()
            a = trie.match(k)
            t1 = time.perf_counter()
            b = naive.match(k)
            t2 = time.perf_counter()
            t_trie += t1 - t0
            t_regex += t2 - t1
            visits.append(trie.visits)
            mismatches += a != b
            matched += len(a)
        visits.sort()
        row = {
            "bindings": len(naive),
            "trie_nodes": trie.node_count(),
            "messages": messages,
            "mismatches": mismatches,
            "mean_queues_matched": round(matched / messages, 3),
            "regex_evaluations_per_message": naive.evaluations,
            "trie_visits_per_message_mean": round(sum(visits) / len(visits), 2),
            "trie_visits_per_message_max": visits[-1],
            "work_ratio": round(naive.evaluations / (sum(visits) / len(visits)), 1),
        }
        if timed:
            row["trie_us_per_message"] = t_trie / messages * 1e6
            row["regex_us_per_message"] = t_regex / messages * 1e6
        rows.append(row)
    return rows
