# Iterator (Node.js)

**What it is.** Walk a collection without knowing how it stores its
elements. A `Playlist` hands out iterators (forward, reverse, by genre)
instead of its array, and `PaginatedIterator` walks a fake paged web API
through the same interface while fetching pages only when it needs them.

Behaviour matches `fixtures/regression/iterator.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

| Role | Code |
|---|---|
| Iterator interface | `hasNext()`, `next()` (JSDoc typedef `CollectionIterator`) |
| Concrete iterators | `ForwardIterator`, `ReverseIterator`, `FilterIterator`, `PaginatedIterator` |
| Aggregate | `Playlist`: `iterator()`, `reverseIterator()`, `genreIterator(genre)` |
| Paged source | `PagedSongApi(songs, pageSize)` → `{ items, hasMore }` |

- `hasNext()` never advances. `FilterIterator` looks ahead to answer it and
  keeps the one match it found until `next()` returns it.
- `next()` at the end throws `IteratorExhaustedError`.
- Playlist iterators copy the array when created, so adding a song later does
  not change an iterator that is already running. Songs are frozen.
- `PaginatedIterator` fetches nothing in its constructor, asks for page *i*
  only when it needs a song from it, and stops once a page says
  `hasMore: false`; `PagedSongApi.fetchCount()` proves it.
- **Node.js note.** JavaScript's built-in protocol is `next() → {value, done}`.
  The classes keep the pattern's two-method interface and also implement
  `[Symbol.iterator]()`, so `for...of` and `[...it]` work. In everyday code a
  generator function (`function*`) is the shortest way to write an iterator.

## When to use it

- Several traversals of one collection (forward, backward, filtered).
- Hiding the storage (array, tree, remote pages) behind one interface.
- Lazy traversal of something expensive, such as a paged HTTP API.

## Trade-offs

| Pro | Con |
|---|---|
| Callers do not depend on the collection's structure | One more object per traversal |
| Several traversals can run at once | Snapshot iterators copy the array |
| Lazy iterators fetch only what is used | A real paged API is async; this one is synchronous to keep the lesson small |

## API

| Member | Description |
|---|---|
| `hasNext()` / `next()` | every iterator; `IteratorExhaustedError` at the end |
| `new ForwardIterator(items)`, `new ReverseIterator(items)` | over any array (copied) |
| `new FilterIterator(source, predicate)` | wraps any iterator |
| `Playlist` | `add(title, genre)`, `size()`, `iterator()`, `reverseIterator()`, `genreIterator(genre)` |
| `new PagedSongApi(songs, pageSize)` | `fetchPage(i)`, `fetchCount()`; `pageSize < 1` → `RangeError` |
| `new PaginatedIterator(api)` | lazily walks every song |

## Usage

```js
const playlist = new Playlist();
playlist.add('Blue Train', 'jazz');
playlist.add('Paranoid', 'rock');
playlist.add('So What', 'jazz');

const jazz = playlist.genreIterator('jazz');
while (jazz.hasNext()) console.log(jazz.next().title); // Blue Train, So What

const api = new PagedSongApi([...playlist], 2);
const titles = [...new PaginatedIterator(api)].map((s) => s.title);
// api.fetchCount() === 2
```

## Common mistakes

- A `hasNext()` that consumes an element (filter iterators especially).
- Off-by-one in the reverse iterator, which skips the first element.
- Mutating the array while iterating it.
- Loading every page up front, or fetching one more empty page after the last.
- Moving on to the next page number before the fetch has succeeded: after a
  failed fetch a retry then skips that page.

## How to run

`playlist.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/iterator/playlist.js
```
