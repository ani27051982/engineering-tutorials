# Iterator

Package `behavioral.iterator` · tests: `tests/unit/behavioral/iterator/`, plus the integration and regression suites.

## How to run

`Playlist.java` has a `main` that runs this lesson on a small example and prints one line per step: one playlist walked forwards, backwards and filtered by genre without exposing its list, then a paged API walked lazily so each page is fetched only when the iteration reaches it. An exhausted iterator throws.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.iterator.Playlist
# or without make:
mvn -q compile && java -cp target/classes behavioral.iterator.Playlist
```

## Concept
Walks a collection without exposing how it is stored. A `Playlist` hands out iterators instead of its list: forward, reverse, and filtered by genre. A fake paged web API (`PagedSongApi`) is walked with the same `java.util.Iterator` interface by `PaginatedIterator`, which fetches pages lazily, so the caller cannot tell a list from a remote, paged source. Behaviour matches `iterator.json` (contract: `designpatterns/contracts/gof2.md`).

| Role | Class |
|---|---|
| Iterator interface | `java.util.Iterator` (`hasNext()`, `next()`), the JDK's own form of the pattern |
| Aggregate | `Playlist` (also `Iterable<Song>`, so it works in for-each loops) |
| Concrete iterators | `ForwardIterator`, `ReverseIterator`, `FilterIterator`, `PaginatedIterator` |
| Paged source | `PageSource` interface, `PagedSongApi` fake, `SongPage(items, hasMore)` |

Rules: `hasNext()` never advances; `next()` on an exhausted iterator throws `NoSuchElementException` and changes nothing. Playlist iterators work on a copy taken when they are created. `FilterIterator` looks ahead by one element and keeps it until `next()` returns it. `PaginatedIterator` fetches nothing in its constructor, fetches page `i` only when its first song is needed, and never fetches after a page said `hasMore == false` (four songs with page size two cost exactly two fetches; an empty API costs one).

## When to use it
- Callers need to walk a collection but must not depend on its storage (array, tree, remote pages).
- You want several traversals of the same collection (reverse, filtered) side by side.
- Data arrives in pages or streams and should be loaded only as far as the caller reads.

## Trade-offs
| Pro | Con |
|---|---|
| One interface for lists, filters and remote pages | Extra classes for what a `for` loop over a list already does |
| Several independent walks at once, each with its own position | An iterator over a live collection must decide what happens when it changes (here: a snapshot) |
| Lazy iterators load only what is read | Look-ahead (`hasNext` on a filter or page) can do real work, such as a fetch |

## API
| Member | Meaning |
|---|---|
| `Song(title, genre)` | record |
| `Playlist` | `add(title, genre)`, `size()`, `iterator()`, `reverseIterator()`, `genreIterator(genre)`, `songs()` (copy) |
| `ForwardIterator<T>(list)`, `ReverseIterator<T>(list)` | over a copy of the list |
| `FilterIterator<T>(source, predicate)` | yields the source's matching elements |
| `PagedSongApi(songs, pageSize)` | `fetchPage(i)` returns songs `[i*k, (i+1)*k)`; `fetchCount()`; `pageSize < 1` → `IllegalArgumentException` |
| `PaginatedIterator(source)` | walks every song of a `PageSource` lazily |

## Usage
```java
Playlist playlist = new Playlist();
playlist.add("Blue Train", "jazz");
playlist.add("Paranoid", "rock");
Iterator<Song> rock = playlist.genreIterator("rock");
rock.next().title(); // "Paranoid"

PagedSongApi api = new PagedSongApi(playlist.songs(), 1);
Iterator<Song> paged = new PaginatedIterator(api);
paged.next();
api.fetchCount(); // 1: the second page is not fetched until it is needed
```

## Common mistakes
- A `hasNext()` that moves the position, so calling it twice skips an element (look-ahead must be buffered).
- A reverse loop that stops at index 1 and never yields the first element.
- Fetching every page up front, or one page past the end after `hasMore == false`.
- Moving on to the next page number before the fetch has succeeded: after a failed fetch a retry then skips that page.
- Iterating over the live list, so adding during a walk throws or yields surprises.
