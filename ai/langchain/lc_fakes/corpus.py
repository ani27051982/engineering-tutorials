"""Where the shared demo corpus lives.

Author: Animesh Kumar Dubey

``data/handbook/*.md`` is a small, made-up engineering handbook (refunds, deploys, incidents,
on-call, rate limits, caching, retention, production access). Every fact in it is short and
checkable, so retrieval and answer quality can be asserted exactly.
"""

from __future__ import annotations

from pathlib import Path

SECTION_DIR = Path(__file__).resolve().parent.parent
HANDBOOK_DIR = SECTION_DIR / "data" / "handbook"
