"""Query normalisation: one canonical spelling per query.

Users type ``"Weather  Radar "``, ``"weather radar"`` and ``"WEATHER RADAR"``;
counted separately, each would get a third of the votes and none might make
the top 5. Every query is normalised the same way before it is counted, stored
in the trie or looked up, so "the same query" means "the same string".

The rules are deliberately small: lower-case (``str.lower``, so non-English
letters survive), keep letters, digits and apostrophes, turn anything else
(punctuation, tabs) into a space, collapse runs of spaces, and cap the length. Real systems add Unicode normalisation (NFKC),
accent folding and per-language rules.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

#: Longer "queries" are pasted text, not searches worth suggesting to others.
MAX_QUERY_LENGTH = 50


def normalize(query: str) -> str:
    """Canonical form of ``query``: lower-case, single spaces, punctuation as spaces; may be ``""``.

    A *prefix* is normalised with the same function, except that a trailing
    space is kept (``"new "`` must not match ``"newark"``), see :func:`normalize_prefix`.
    """
    kept = "".join(ch if ch.isalnum() or ch in " '" else " " for ch in query.lower())
    return " ".join(kept.split())[:MAX_QUERY_LENGTH]


def normalize_prefix(prefix: str) -> str:
    """Like :func:`normalize`, but a trailing space typed by the user is meaningful and kept."""
    core = normalize(prefix)
    if core and prefix[-1:].isspace() and len(core) < MAX_QUERY_LENGTH:
        return core + " "
    return core
