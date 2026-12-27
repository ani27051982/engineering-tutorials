"""Query normalisation: one canonical spelling per query.

Users type ``"Weather  Radar "``, ``"weather radar"`` and ``"WEATHER RADAR"``;
counted separately, each would get a third of the votes and none might make
the top 5. Every query is normalised the same way before it is counted, stored
in the trie or looked up, so "the same query" means "the same string".

The rules are deliberately small: one Unicode form (NFKC, so an accent typed
as a separate character is the same letter), lower-case, keep letters, digits,
the marks that belong to a letter (the vowel signs of Hindi or Tamil) and
apostrophes inside a word, turn anything else (punctuation, tabs, quotes around
a word) into a space, collapse runs of spaces, and cap the length. Characters
that show nothing (format characters, variation selectors, fillers) are
dropped, so they cannot hide a blocked word. Real systems add accent folding
and per-language rules.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import re
import unicodedata

#: Longer "queries" are pasted text, not searches worth suggesting to others.
MAX_QUERY_LENGTH = 50

#: Marks and letters that show nothing, although their category is not Cf (format): the grapheme joiner,
#: Hangul fillers, two Khmer vowels, Mongolian and general variation selectors.
_INVISIBLE = re.compile("[\u034f\u115f\u1160\u17b4\u17b5\u180b-\u180f\u3164\ufe00-\ufe0f\uffa0"
                        "\U000e0100-\U000e01ef]")


def normalize(query: str) -> str:
    """Canonical form of ``query``: lower-case, single spaces, punctuation as spaces; may be ``""``.

    A *prefix* is normalised with the same function, except that a trailing
    space is kept (``"new "`` must not match ``"newark"``), see :func:`normalize_prefix`.
    """
    if not query.isascii():
        visible = "".join(ch for ch in _INVISIBLE.sub("", query) if unicodedata.category(ch) != "Cf")
        query = unicodedata.normalize("NFKC", unicodedata.normalize("NFKC", visible).lower())
    kept: list[str] = []
    after_letter = False  # a mark only counts on a letter: the one after an emoji is not a word
    for ch in query.lower():
        after_letter = ch.isalnum() or (after_letter and unicodedata.category(ch)[0] == "M")
        kept.append(ch if after_letter or ch == "'" else " ")
    words = (word.strip("'") for word in "".join(kept).split())
    # The cut can end in a space or an apostrophe: strip, or normalising twice would change the query.
    return " ".join(word for word in words if word)[:MAX_QUERY_LENGTH].rstrip(" '")


def normalize_prefix(prefix: str) -> str:
    """Like :func:`normalize`, but a trailing space typed by the user is meaningful and kept."""
    core = normalize(prefix)
    if core and prefix[-1:].isspace() and len(core) < MAX_QUERY_LENGTH:
        return core + " "
    return core
