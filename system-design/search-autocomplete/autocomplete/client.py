"""What the search box does before a request leaves the browser: debounce, minimum length, a local cache.

Sending one request per keystroke is wasteful: a fast typist presses a key
every 100 to 150 ms and nobody reads the suggestions for a prefix that is
replaced a tenth of a second later. Three client-side rules remove most of
those requests before they cost anything:

* **Debounce**: send a request only once the user has paused for
  ``debounce_ms`` (a keystroke followed by another one sooner is skipped).
  The answer then arrives ``debounce_ms`` later than without debouncing, so
  the value is a trade between load and how "live" the box feels: 100 to 200 ms
  is typical.
* **Minimum length**: no request for prefixes shorter than ``min_length``
  (one-letter prefixes carry little information and are the most expensive
  for a shard to answer when they straddle ranges).
* **Browser cache**: an answer already received in this session (the user
  deleted a character and typed it again) is reused; the ``Cache-Control``
  header from :func:`autocomplete.edge.cache_control` says for how long.
* **Dead prefixes**: once a prefix of 3 or more characters came back empty
  (no completion and no correction), no longer prefix of it can have one
  either (a stored prefix within one edit of ``p + c`` means one within one
  edit of ``p``), so the client stops asking until the user deletes back.
  Long-tail searches ("weather boston") would otherwise send every remaining
  keystroke to every shard as a correction lookup.

A typing session is a list of ``(time_ms, text in the box)``: one entry per
key press, including backspaces (the text gets shorter).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass

from autocomplete.text import normalize_prefix

#: Prefixes shorter than this are never corrected, so an empty answer for them proves nothing.
DEAD_PREFIX_MIN_LENGTH = 3


@dataclass(frozen=True)
class ClientPolicy:
    """How the search box sends requests."""

    debounce_ms: int = 150
    min_length: int = 1
    browser_cache: bool = True
    skip_dead_prefixes: bool = True

    def __post_init__(self) -> None:
        if self.debounce_ms < 0 or self.min_length < 1:
            raise ValueError("debounce_ms must be >= 0 and min_length >= 1")


#: One request per keystroke: the baseline.
NO_POLICY = ClientPolicy(debounce_ms=0, min_length=1, browser_cache=False, skip_dead_prefixes=False)


@dataclass
class ClientStats:
    """Keystrokes typed and what happened to them."""

    keystrokes: int = 0
    sent: int = 0
    debounced: int = 0
    too_short: int = 0
    browser_hits: int = 0
    dead_skipped: int = 0


def requests_for_session(session: list[tuple[int, str]], policy: ClientPolicy,
                         stats: ClientStats | None = None,
                         came_back_empty: Callable[[str], bool] | None = None) -> list[tuple[int, str]]:
    """The ``(send_time_ms, prefix)`` requests one typing session produces under ``policy``.

    A keystroke at ``t`` sends at ``t + debounce_ms`` if the next keystroke
    comes later than that (or never). The text is sent as typed; the server
    normalises it. ``came_back_empty(text)`` tells the client whether the
    answer to a request it sent was empty (the server's reply); without it
    dead prefixes are not tracked.
    """
    stats = stats if stats is not None else ClientStats()
    seen: set[str] = set()
    out: list[tuple[int, str]] = []
    dead: str | None = None
    for i, (t, text) in enumerate(session):
        stats.keystrokes += 1
        nxt = session[i + 1][0] if i + 1 < len(session) else None
        if policy.debounce_ms and nxt is not None and nxt - t < policy.debounce_ms:
            stats.debounced += 1
            continue
        if len(text.strip()) < policy.min_length:
            stats.too_short += 1
            continue
        if policy.browser_cache and text in seen:
            stats.browser_hits += 1
            continue
        p = normalize_prefix(text)
        if policy.skip_dead_prefixes and dead is not None and p.startswith(dead):
            stats.dead_skipped += 1
            continue
        seen.add(text)
        out.append((t + policy.debounce_ms, text))
        stats.sent += 1
        if (policy.skip_dead_prefixes and came_back_empty is not None and len(p) >= DEAD_PREFIX_MIN_LENGTH
                and came_back_empty(text)):
            dead = p
    return out
