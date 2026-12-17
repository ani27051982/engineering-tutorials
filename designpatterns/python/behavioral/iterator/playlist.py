"""Iterator: walk a collection without knowing how it is stored.

* ``ForwardIterator`` and ``ReverseIterator`` walk any list.
* ``FilterIterator`` wraps another iterator and yields only matching items.
* ``Playlist`` is the *aggregate*: it hands out iterators instead of its list.
* ``PaginatedIterator`` walks a fake paged web API (``PagedSongApi``),
  fetching one page at a time, only when it needs the next song.

Every iterator has the same two-method interface, ``has_next()`` and
``next()``, plus Python's own protocol (``__iter__``/``__next__``) so it also
works in a ``for`` loop. ``has_next()`` never advances, and ``next()`` on an
exhausted iterator raises ``IteratorExhaustedError``.

Behaviour matches ``fixtures/regression/iterator.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable, Iterator, Sequence
from dataclasses import dataclass
from typing import Generic, Protocol, TypeVar

T = TypeVar("T")
T_co = TypeVar("T_co", covariant=True)


class IteratorExhaustedError(LookupError):
    """Raised by ``next()`` when there is no element left."""


class CollectionIterator(Protocol[T_co]):
    """The iterator interface every class in this module implements."""

    def has_next(self) -> bool:
        """Return whether ``next()`` would return an element. Never advances."""
        ...

    def next(self) -> T_co:
        """Return the next element and advance; raise ``IteratorExhaustedError`` at the end."""
        ...


class _PythonProtocol(Generic[T]):
    """Mixin: adapt ``has_next``/``next`` to Python's iterator protocol."""

    def has_next(self) -> bool:  # pragma: no cover - always overridden
        raise NotImplementedError

    def next(self) -> T:  # pragma: no cover - always overridden
        raise NotImplementedError

    def __iter__(self) -> Iterator[T]:
        """Return ``self``: an iterator is its own iterable, as in the standard library."""
        return self

    def __next__(self) -> T:
        """Translate the tutorial interface into ``StopIteration`` for ``for`` loops."""
        if not self.has_next():
            raise StopIteration
        return self.next()


class ForwardIterator(_PythonProtocol[T]):
    """Walks a list from the first element to the last."""

    def __init__(self, items: Sequence[T]) -> None:
        """Iterate over a private copy of ``items``, so later changes to the list do not leak in."""
        self._items = list(items)
        self._pos = 0

    def has_next(self) -> bool:
        """Return whether an element is left."""
        return self._pos < len(self._items)

    def next(self) -> T:
        """Return the next element."""
        if not self.has_next():
            raise IteratorExhaustedError("forward iterator is exhausted")
        item = self._items[self._pos]
        self._pos += 1
        return item


class ReverseIterator(_PythonProtocol[T]):
    """Walks a list from the last element to the first."""

    def __init__(self, items: Sequence[T]) -> None:
        """Iterate over a private copy of ``items``."""
        self._items = list(items)
        # Position of the next element to return; -1 means exhausted. Starting
        # at len - 1 (not len) is the classic off-by-one to get right.
        self._pos = len(self._items) - 1

    def has_next(self) -> bool:
        """Return whether an element is left."""
        return self._pos >= 0

    def next(self) -> T:
        """Return the next element (walking backwards)."""
        if not self.has_next():
            raise IteratorExhaustedError("reverse iterator is exhausted")
        item = self._items[self._pos]
        self._pos -= 1
        return item


class FilterIterator(_PythonProtocol[T]):
    """Yields only the elements of ``source`` for which ``predicate`` is true.

    To answer ``has_next()`` it must find the next match, so it pulls from the
    source and keeps that one element buffered until ``next()`` hands it out.
    Without the buffer, ``has_next()`` would consume a match and the caller
    would never see it.
    """

    _EMPTY = object()

    def __init__(self, source: CollectionIterator[T], predicate: Callable[[T], bool]) -> None:
        """Wrap ``source``; ``predicate`` decides which elements pass."""
        self._source = source
        self._predicate = predicate
        self._buffered: object = self._EMPTY

    def has_next(self) -> bool:
        """Look ahead to the next match (once) and report whether there is one."""
        while self._buffered is self._EMPTY and self._source.has_next():
            candidate = self._source.next()
            if self._predicate(candidate):
                self._buffered = candidate
        return self._buffered is not self._EMPTY

    def next(self) -> T:
        """Return the next matching element."""
        if not self.has_next():
            raise IteratorExhaustedError("filter iterator is exhausted")
        item = self._buffered
        self._buffered = self._EMPTY
        return item  # type: ignore[return-value]


@dataclass(frozen=True)
class Song:
    """One playlist entry."""

    title: str
    genre: str


class Playlist:
    """The aggregate: owns the songs and creates iterators over them."""

    def __init__(self) -> None:
        """Create an empty playlist."""
        self._songs: list[Song] = []

    def add(self, title: str, genre: str) -> Song:
        """Append a song and return it."""
        song = Song(title, genre)
        self._songs.append(song)
        return song

    def size(self) -> int:
        """Return the number of songs."""
        return len(self._songs)

    def iterator(self) -> ForwardIterator[Song]:
        """Return an iterator in insertion order over a snapshot of the songs."""
        return ForwardIterator(self._songs)

    def reverse_iterator(self) -> ReverseIterator[Song]:
        """Return an iterator from the last song to the first."""
        return ReverseIterator(self._songs)

    def genre_iterator(self, genre: str) -> FilterIterator[Song]:
        """Return an iterator over the songs of one genre, in insertion order."""
        return FilterIterator(self.iterator(), lambda song: song.genre == genre)

    def __iter__(self) -> Iterator[Song]:
        """Support ``for song in playlist``."""
        return self.iterator()


@dataclass(frozen=True)
class SongPage:
    """One page returned by the paged API."""

    items: tuple[Song, ...]
    has_more: bool


class PagedSongApi:
    """A fake paged web API: ``fetch_page(i)`` returns songs ``[i*k, (i+1)*k)``.

    ``fetch_count()`` counts calls, which is how the tests prove that the
    paginated iterator is lazy.
    """

    def __init__(self, songs: Sequence[Song], page_size: int) -> None:
        """Serve ``songs`` in pages of ``page_size``.

        Raises:
            ValueError: if ``page_size`` is less than 1.
        """
        if page_size < 1:
            raise ValueError(f"page_size must be at least 1: {page_size}")
        self._songs = tuple(songs)
        self.page_size = page_size
        self._fetches = 0

    def fetch_page(self, index: int) -> SongPage:
        """Return page ``index`` (0-based). Each call counts as one network round trip."""
        self._fetches += 1
        start = index * self.page_size
        end = start + self.page_size
        return SongPage(self._songs[start:end], end < len(self._songs))

    def fetch_count(self) -> int:
        """Return how many pages were fetched so far."""
        return self._fetches


class PaginatedIterator(_PythonProtocol[Song]):
    """Walks every song of a ``PagedSongApi``, one page at a time.

    Nothing is fetched in the constructor. A page is fetched only when the
    caller needs a song that is not loaded yet, and never after a page said
    ``has_more=False``.
    """

    def __init__(self, api: PagedSongApi) -> None:
        """Iterate over ``api`` lazily."""
        self._api = api
        self._page: tuple[Song, ...] = ()
        self._pos_in_page = 0
        self._next_page = 0
        self._has_more = True

    def _ensure_loaded(self) -> None:
        # Loop, not `if`: an empty page that still says has_more must not end
        # the iteration early.
        while self._pos_in_page >= len(self._page) and self._has_more:
            page = self._api.fetch_page(self._next_page)
            self._next_page += 1
            self._page, self._pos_in_page, self._has_more = page.items, 0, page.has_more

    def has_next(self) -> bool:
        """Return whether a song is left, fetching the next page if needed."""
        self._ensure_loaded()
        return self._pos_in_page < len(self._page)

    def next(self) -> Song:
        """Return the next song."""
        if not self.has_next():
            raise IteratorExhaustedError("paginated iterator is exhausted")
        song = self._page[self._pos_in_page]
        self._pos_in_page += 1
        return song


def main() -> None:
    """Demo: forward, reverse and filtered playlist iterators, and a lazy paged API.

    Run from ``designpatterns/python``::

        python3 -m behavioral.iterator.playlist
    """
    print("== Iterator (playlist) ==")
    playlist = Playlist()
    for title, genre in (("Blue", "jazz"), ("Roads", "rock"), ("So What", "jazz"), ("Creep", "rock")):
        playlist.add(title, genre)
    print(f"forward -> {[song.title for song in playlist]}")
    print(f"reverse -> {[song.title for song in playlist.reverse_iterator()]}")
    jazz = playlist.genre_iterator("jazz")
    # has_next() looks ahead but never advances: asking twice still returns the same song.
    print(f"genre 'jazz': has_next() {jazz.has_next()}, has_next() {jazz.has_next()}, next() {jazz.next().title}")
    print(f"  rest -> {[song.title for song in jazz]}")
    print(f"genre 'polka' -> has_next() {playlist.genre_iterator('polka').has_next()}")

    songs = [Song(f"Track {i}", "pop") for i in range(1, 6)]
    api = PagedSongApi(songs, page_size=2)
    paged = PaginatedIterator(api)
    print(f"PaginatedIterator created -> pages fetched {api.fetch_count()} (lazy)")
    print(f"first song -> {paged.next().title}, pages fetched {api.fetch_count()}")
    rest = [song.title for song in paged]
    print(f"rest -> {rest}, pages fetched {api.fetch_count()}")
    try:
        paged.next()
    except IteratorExhaustedError as exc:
        print(f"next() at the end -> error: {exc}")
    try:
        PagedSongApi(songs, page_size=0)
    except ValueError as exc:
        print(f"PagedSongApi(page_size=0) -> error: {exc}")


if __name__ == "__main__":
    main()
