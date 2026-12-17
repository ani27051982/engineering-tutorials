"""Iterator pattern: playlist iterators and a lazily paged API."""

from behavioral.iterator.playlist import (
    CollectionIterator,
    FilterIterator,
    ForwardIterator,
    IteratorExhaustedError,
    PagedSongApi,
    PaginatedIterator,
    Playlist,
    ReverseIterator,
    Song,
    SongPage,
)

__all__ = [
    "CollectionIterator",
    "FilterIterator",
    "ForwardIterator",
    "IteratorExhaustedError",
    "PagedSongApi",
    "PaginatedIterator",
    "Playlist",
    "ReverseIterator",
    "Song",
    "SongPage",
]
