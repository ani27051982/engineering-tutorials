"""Regression: every case in fixtures/regression/iterator.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.iterator import IteratorExhaustedError, PagedSongApi, PaginatedIterator, Playlist
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

CASES = load_fixture("iterator")["cases"]


def run_case(case: dict[str, Any]) -> list[Any]:
    """Build the iterator the case names and apply its ops."""
    playlist = Playlist()
    for song in case["songs"]:
        playlist.add(song["title"], song["genre"])
    spec = case["iterator"]
    api = None
    if spec["kind"] == "forward":
        it: Any = playlist.iterator()
    elif spec["kind"] == "reverse":
        it = playlist.reverse_iterator()
    elif spec["kind"] == "genre":
        it = playlist.genre_iterator(spec["genre"])
    elif spec["kind"] == "paged":
        api = PagedSongApi(list(playlist), spec["page_size"])
        it = PaginatedIterator(api)
    else:
        raise ValueError(spec["kind"])

    out: list[Any] = []
    for op in case["ops"]:
        if op[0] == "has_next":
            out.append(it.has_next())
        elif op[0] == "next":
            try:
                out.append(it.next().title)
            except IteratorExhaustedError:
                out.append("error")
        elif op[0] == "drain":
            rest = []
            while it.has_next():
                rest.append(it.next().title)
            out.append(rest)
        elif op[0] == "fetches":
            assert api is not None, "fetches only applies to the paged iterator"
            out.append(api.fetch_count())
        else:
            raise ValueError(op[0])
    return out


@pytest.mark.parametrize("case", CASES, ids=lambda c: c["name"])
def test_iterator_case(case: dict[str, Any]) -> None:
    assert run_case(case) == case["expected"]
