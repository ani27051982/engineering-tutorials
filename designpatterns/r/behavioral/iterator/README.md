# Iterator (R)

**What it is.** A way to walk a collection without knowing how it is stored. A `Playlist`
hands out iterators (forward, reverse, filtered by genre) instead of its list, and a fake
paged web API is walked through the same `has_next()` / `next_item()` interface by a
`PaginatedIterator` that fetches pages only when it needs them. (`next` is a reserved word
in R, hence `next_item`.)

**When to use it.** Callers must not depend on how data is stored (list, tree, remote
pages); several different walks of one collection are needed; data arrives in pages and
should load only as far as the caller reads.

## Trade-offs

| Pros | Cons |
|---|---|
| One interface for lists, filters and remote pages | More classes than a `for` loop over a list |
| Several independent walks, each with its own position | Look-ahead (`has_next()` on a filter or a paged source) can do real work, such as a fetch |
| Lazy iterators load only what is read | In R, vectorised code (`Filter`, `vapply`) is often the simpler choice for in-memory data |

## Rules (match `fixtures/regression/iterator.json`)

* `has_next()` never advances; `next_item()` at the end raises `iterator_exhausted_error`
  and changes nothing.
* Playlist iterators work on a copy (R copies lists on assignment), so adding a song later
  does not change a running iterator.
* `FilterIterator` buffers one look-ahead element (wrapped in a list, so `NULL` survives).
* `PagedSongApi$fetch_page(i)` (0-based) returns songs `[i*k, (i+1)*k)` and counts one fetch;
  a page size below 1 raises `invalid_page_size_error`.
* `PaginatedIterator` fetches nothing on creation and never after `has_more = FALSE`: four
  songs with page size two cost exactly two fetches; an empty API costs one.

## API

| Name | Purpose |
|---|---|
| `Iterator` | Interface: `has_next()`, `next_item()` |
| `ForwardIterator$new(list)`, `ReverseIterator$new(list)` | Walk a list |
| `FilterIterator$new(source, predicate)` | Matching elements of any iterator |
| `Song(title, genre)`, `Playlist$new()`: `add()`, `size()`, `songs()`, `iterator()`, `reverse_iterator()`, `genre_iterator(genre)` | Aggregate |
| `SongPage(items, has_more)`, `PagedSongApi$new(songs, page_size)`: `fetch_page(i)`, `fetch_count()` | Fake paged API |
| `PaginatedIterator$new(source)` | Lazy walk over any object with `fetch_page()` |
| `collect_items(it)` | Drain an iterator into a list |

## Usage

```r
p <- Playlist$new()
p$add("Blue Train", "jazz"); p$add("Paranoid", "rock")
rock <- p$genre_iterator("rock")
rock$next_item()$title        # "Paranoid"

api <- PagedSongApi$new(p$songs(), 1)
it <- PaginatedIterator$new(api)
it$next_item(); api$fetch_count()   # 1: page 2 not fetched yet
```

## Common mistakes

* A `has_next()` that moves the position, so calling it twice skips an element.
* A reverse loop that starts one past the end or stops before index 1.
* Fetching every page up front, or one more page after `has_more = FALSE`.
* Building iterators in a loop without `force()`, so every closure sees the last value.

## How to run

`iterator.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/iterator/iterator.R
```
