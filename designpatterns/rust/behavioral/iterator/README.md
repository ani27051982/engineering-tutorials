# Iterator (Rust)

**Concept.** Walk a collection without knowing how it is stored. A `Playlist`
hands out iterators (forward, reverse, filtered by genre) instead of its
`Vec`, and a fake paged web API is walked through the same interface by a
`PaginatedIterator` that fetches pages only when it needs them.

Rules (`fixtures/regression/iterator.json`, contract in
`designpatterns/contracts/gof2.md`): `has_next` never advances;
`next_item` on an exhausted iterator returns `Err(IteratorError::Exhausted)`
and changes nothing; playlist iterators work on a copy taken at creation;
`PagedSongApi::fetch_page(i)` returns songs `[i*k, (i+1)*k)` and counts one
fetch per call; the paginated iterator fetches nothing on creation and never
after a page said `has_more == false` (four songs, page size two: exactly two
fetches; an empty API: one).

**When to use.** Callers must not depend on how data is stored (vector, tree,
remote pages); several different walks of one collection are needed; data
arrives in pages and should load only as far as the caller reads.

## Trade-offs

* Pro: one interface for vectors, filters and remote pages; several
  independent walks at once, each with its own position.
* Con: more types than a `for` loop; look-ahead (`has_next` on a filter or a
  paged source) can do real work, such as a fetch, so it takes `&mut self`.
* Rust: the standard `Iterator` trait **is** this pattern, with a single
  `next() -> Option<T>`. This lesson spells out the classic two-method form
  (`ItemIterator::{has_next, next_item}`) to match the other languages;
  `next_item` avoids clashing with `Iterator::next`. `into_std` adapts any of
  them, so `map`, `filter` and `for` loops still work.

## API

| Item | Meaning |
|---|---|
| `trait ItemIterator<T> { has_next(&mut self) -> bool, next_item(&mut self) -> Result<T, IteratorError> }` | iterator interface |
| `ForwardIterator::new(&[T])`, `ReverseIterator::new(&[T])` | walk a copy of a slice |
| `FilterIterator::new(source, predicate)` | yields matching elements, buffering one look-ahead |
| `Song { title, genre }`, `Playlist::{new, add, size, songs, iterator, reverse_iterator, genre_iterator}` | the aggregate |
| `PagedSongApi::new(&[Song], page_size) -> Result<_, IteratorError>`, `fetch_count()` | fake paged API (`trait PageSource { fetch_page }`) |
| `PaginatedIterator::new(source)`, `source()` | lazy walk over any `PageSource` |
| `collect(&mut dyn ItemIterator<T>)`, `into_std(it)` | helpers |
| `IteratorError::{Exhausted, InvalidPageSize}` | errors |

## Usage

```rust
use designpatterns::behavioral::iterator::{collect, ItemIterator, PagedSongApi, PaginatedIterator, Playlist};

let mut playlist = Playlist::new();
playlist.add("Blue Train", "jazz");
playlist.add("Paranoid", "rock");
let mut rock = playlist.genre_iterator("rock");
assert_eq!(rock.next_item().unwrap().title, "Paranoid");

let mut paged = PaginatedIterator::new(PagedSongApi::new(&playlist.songs(), 1).unwrap());
paged.next_item().unwrap();
assert_eq!(paged.source().fetch_count(), 1); // page 2 not fetched yet
assert_eq!(collect(&mut paged).len(), 1);
```

## Common mistakes

* A `has_next` that moves the position, so calling it twice skips an element.
* A reverse walk that stops before index 0 (with `usize`, counting down a
  "remaining" counter avoids the `-1` problem entirely).
* Fetching all pages up front, or one more page after `has_more == false`.
* Iterating over the live `Vec` while adding to it (the borrow checker stops
  this in Rust; the copy-on-create rule keeps the behaviour the same everywhere).

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_iterator
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
