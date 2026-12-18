"""A deterministic token counter (STAND-IN for a real tokenizer such as tiktoken).

Author: Animesh Kumar Dubey

Real models count tokens with a byte-pair encoder: roughly 3 to 4 characters of English per
token, punctuation usually its own token. This stand-in counts words and punctuation marks,
which is close enough to teach budgeting, trimming and token-aware splitting, and is exactly
reproducible on every machine. Never use it to estimate a real bill: plug the provider's
tokenizer in instead (the lessons show where).
"""

from __future__ import annotations

import re

_TOKEN = re.compile(r"\w+|[^\w\s]")


def tokenize(text: str) -> list[str]:
    """Split text into stand-in tokens: runs of word characters, or one punctuation mark."""
    return _TOKEN.findall(text)


def count_tokens(text: str) -> int:
    """Number of stand-in tokens in ``text``."""
    return len(tokenize(text))
