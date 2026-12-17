# Iterator

**Walk the elements of a collection without knowing how it stores them.**
A `Playlist` hands out iterators (forward, reverse, by genre) instead of its
list, and `PaginatedIterator` walks a fake paged web API with the same
interface while fetching pages only when it needs them.

Behaviour matches `fixtures/regression/iterator.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

| Role | Class |
|---|---|
| Iterator interface | `CollectionIterator` (Protocol): `has_next()`, `next()` |
| Concrete iterators | `ForwardIterator`, `ReverseIterator`, `FilterIterator`, `PaginatedIterator` |
| Aggregate | `Playlist` (`iterator()`, `reverse_iterator()`, `genre_iterator(genre)`) |
| Paged source | `PagedSongApi(songs, page_size)` → `SongPage(items, has_more)` |

- `has_next()` never advances. `FilterIterator` must look ahead to answer
  it, so it keeps the one matching element it found until `next()` hands it
  out.
- `next()` at the end raises `IteratorExhaustedError` (a `LookupError`).
- Playlist iterators copy the list when created, so adding a song later does
  not change an iterator that is already running.
- `PaginatedIterator` fetches nothing up front. It asks for page *i* only
  when it needs the first song of that page, and stops asking once a page
  says `has_more=False`. `PagedSongApi.fetch_count()` proves it.
- Every iterator also implements `__iter__`/`__next__`, so `for song in
  playlist` and `list(it)` work.

## When to use it

- Several ways to traverse one collection (forward, backward, filtered).
- Hiding the storage (list, tree, remote pages) behind one interface.
- Lazy traversal of something expensive, such as a paged HTTP API.

## Trade-offs

| Pro | Con |
|---|---|
| Callers do not depend on the collection's structure | One more object per traversal |
| Several traversals can run at once, each with its own position | Snapshot iterators copy the list; live iterators must handle changes |
| Lazy iterators fetch only what is used | A lazy iterator holds a page in memory and can see a changing source |

In everyday Python a generator function (`yield`) is the shortest way to
write an iterator. The explicit classes here show the pattern's moving parts:
position, look-ahead and lazy loading.

## API

| Member | Meaning |
|---|---|
| `has_next() -> bool` | is there another element (never advances) |
| `next() -> T` | return it and advance; `IteratorExhaustedError` at the end |
| `ForwardIterator(items)`, `ReverseIterator(items)` | over any sequence (copied) |
| `FilterIterator(source, predicate)` | wraps any iterator |
| `Playlist` | `add(title, genre) -> Song`, `size()`, `iterator()`, `reverse_iterator()`, `genre_iterator(genre)` |
| `PagedSongApi(songs, page_size)` | `fetch_page(i) -> SongPage`, `fetch_count()`; `page_size < 1` → `ValueError` |
| `PaginatedIterator(api)` | lazily walks every song of `api` |

## Usage

```python
from behavioral.iterator import PagedSongApi, PaginatedIterator, Playlist

playlist = Playlist()
playlist.add("Blue Train", "jazz")
playlist.add("Paranoid", "rock")
playlist.add("So What", "jazz")

jazz = playlist.genre_iterator("jazz")
while jazz.has_next():
    print(jazz.next().title)  # Blue Train, So What

api = PagedSongApi(list(playlist), page_size=2)
titles = [song.title for song in PaginatedIterator(api)]
assert api.fetch_count() == 2
```

## Common mistakes

- A `has_next()` that consumes an element (filter iterators especially).
- Off-by-one in the reverse iterator, which skips the first element.
- Iterating the live list while it is being changed.
- Loading every page up front, or asking for one more empty page after the
  last one.

## How to run

The `main()` at the end of [playlist.py](playlist.py) is a runnable demo
(forward, reverse and filtered playlist iterators, and a lazy paged API); run
it from the language folder:

```bash
cd designpatterns/python
python3 -m behavioral.iterator.playlist
```
