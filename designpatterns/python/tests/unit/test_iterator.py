"""Unit tests for the Iterator pattern (behavioral/iterator).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.iterator import (
    FilterIterator,
    ForwardIterator,
    IteratorExhaustedError,
    PagedSongApi,
    PaginatedIterator,
    Playlist,
    ReverseIterator,
    Song,
)

pytestmark = pytest.mark.unit


def make_playlist() -> Playlist:
    playlist = Playlist()
    playlist.add("Blue Train", "jazz")
    playlist.add("Paranoid", "rock")
    playlist.add("So What", "jazz")
    return playlist


def titles(it: ForwardIterator[Song] | ReverseIterator[Song] | FilterIterator[Song] | PaginatedIterator) -> list[str]:
    out = []
    while it.has_next():
        out.append(it.next().title)
    return out


def test_forward_and_reverse_orders() -> None:
    playlist = make_playlist()
    assert titles(playlist.iterator()) == ["Blue Train", "Paranoid", "So What"]
    assert titles(playlist.reverse_iterator()) == ["So What", "Paranoid", "Blue Train"]


def test_next_on_exhausted_iterator_raises_and_stays_exhausted() -> None:
    it = ForwardIterator([1])
    assert it.next() == 1
    with pytest.raises(IteratorExhaustedError):
        it.next()
    with pytest.raises(LookupError):  # IteratorExhaustedError is a LookupError
        it.next()
    assert not it.has_next()


def test_empty_collections() -> None:
    for it in (ForwardIterator([]), ReverseIterator([]), Playlist().genre_iterator("jazz")):
        assert not it.has_next()
        with pytest.raises(IteratorExhaustedError):
            it.next()


def test_has_next_is_idempotent() -> None:
    it = make_playlist().genre_iterator("jazz")
    for _ in range(5):
        assert it.has_next()
    assert it.next().title == "Blue Train"
    assert it.has_next() and it.has_next()
    assert it.next().title == "So What"
    assert not it.has_next()


def test_genre_with_no_match_is_empty() -> None:
    it = make_playlist().genre_iterator("blues")
    assert not it.has_next()
    with pytest.raises(IteratorExhaustedError):
        it.next()


def test_filter_wraps_any_iterator() -> None:
    evens = FilterIterator(ReverseIterator([1, 2, 3, 4, 5, 6]), lambda n: n % 2 == 0)
    assert list(evens) == [6, 4, 2]


def test_iterator_is_a_snapshot_of_the_playlist() -> None:
    playlist = make_playlist()
    it = playlist.iterator()
    playlist.add("Late addition", "pop")
    assert titles(it) == ["Blue Train", "Paranoid", "So What"]
    assert playlist.size() == 4


def test_python_for_loop_protocol() -> None:
    assert [s.title for s in make_playlist()] == ["Blue Train", "Paranoid", "So What"]
    it = ForwardIterator("ab")
    assert next(it) == "a"
    assert list(it) == ["b"]


def test_paged_api_pages_and_counts() -> None:
    songs = [Song(f"T{i}", "pop") for i in range(5)]
    api = PagedSongApi(songs, 2)
    page = api.fetch_page(2)
    assert [s.title for s in page.items] == ["T4"]
    assert page.has_more is False
    assert api.fetch_page(0).has_more is True
    assert api.fetch_count() == 2


def test_paged_api_rejects_page_size_below_one() -> None:
    with pytest.raises(ValueError):
        PagedSongApi([], 0)


def test_paginated_iterator_is_lazy() -> None:
    api = PagedSongApi([Song(f"T{i}", "pop") for i in range(5)], 2)
    it = PaginatedIterator(api)
    assert api.fetch_count() == 0, "constructor must not fetch"
    assert it.next().title == "T0"
    assert it.next().title == "T1"
    assert api.fetch_count() == 1
    assert it.has_next()
    assert api.fetch_count() == 2
    assert titles(it) == ["T2", "T3", "T4"]
    assert api.fetch_count() == 3
    with pytest.raises(IteratorExhaustedError):
        it.next()
    assert api.fetch_count() == 3, "no fetch after a page said has_more=False"


def test_paginated_iterator_on_empty_api_fetches_once() -> None:
    api = PagedSongApi([], 3)
    it = PaginatedIterator(api)
    assert not it.has_next()
    assert not it.has_next()
    assert api.fetch_count() == 1


def test_paginated_iterator_skips_empty_pages_that_say_has_more() -> None:
    class GappyApi(PagedSongApi):
        """Page 0 is empty but claims more pages follow (a real API quirk)."""

        def fetch_page(self, index: int):  # type: ignore[no-untyped-def]
            page = super().fetch_page(index)
            if index == 0:
                return type(page)((), True)
            return page

    it = PaginatedIterator(GappyApi([Song("A", "x"), Song("B", "x"), Song("C", "x")], 2))
    assert titles(it) == ["C"]
