"""Text analysis: tokenise, lowercase, drop stop words, stem.

A search engine never matches the text you typed against the text you
stored: both go through the same **analyzer** first, and the index holds the
resulting *terms*. "Indexing Stores" and "indexed store" must both become
``index stor`` or a search for one will not find the other.

This analyzer is deliberately small:

1. split on anything that is not a letter or digit, lowercase;
2. drop a short list of English stop words (``the``, ``and``, ``of``...);
3. stem with a few suffix rules (``-ies`` to ``-y``, ``-sses`` to ``-ss``,
   plural ``-s``, ``-ing``, ``-ed`` with a doubled consonant undone, and a
   final ``-e``). It is a light suffix stripper, not the Porter algorithm, and
   it makes the same kind of mistakes stemmers make (``news`` becomes ``new``).

The same :func:`analyze` runs at index time and at query time, which is the
one rule that matters (see the regression test about analysing only one side).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import re
from functools import lru_cache

#: A run of letters and digits of any script (``\w`` without the underscore).
_WORD = re.compile(r"[^\W_]+")

STOP_WORDS = frozenset(
    "a an and are as at be but by for from has have if in into is it its no not of on or so such that the their "
    "then there these they this to was were will with".split()
)


@lru_cache(maxsize=1 << 16)
def stem(word: str) -> str:
    """Strip common English suffixes (a light stemmer, deterministic and dependency-free)."""
    w = word
    if len(w) > 4 and w.endswith("ies"):
        w = w[:-3] + "y"
    elif w.endswith("sses"):
        w = w[:-2]
    elif len(w) > 3 and w.endswith("s") and not w.endswith(("ss", "us", "is")):
        w = w[:-1]
    for suffix, minimum in (("ing", 6), ("ed", 5)):
        if len(w) >= minimum and w.endswith(suffix):
            w = w[: -len(suffix)]
            if len(w) > 2 and w[-1] == w[-2] and w[-1] not in "lsz":
                w = w[:-1]
            break
    if len(w) > 4 and w.endswith("e"):
        w = w[:-1]
    return w


def tokenize(text: str) -> list[str]:
    """Lowercased words, before stop words and stemming."""
    return _WORD.findall(text.lower())


def analyze(text: str) -> list[str]:
    """The terms of ``text``, in order, with repeats (term frequency matters for BM25)."""
    return [stem(w) for w in tokenize(text) if w not in STOP_WORDS]
