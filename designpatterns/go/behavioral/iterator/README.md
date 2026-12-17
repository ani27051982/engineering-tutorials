# Iterator (Go)

**What it is.** Walk a collection without knowing how it stores its
elements. A `Playlist` hands out iterators (forward, reverse, by genre)
instead of its slice, and `PaginatedIterator` walks a fake paged web API
through the same interface while fetching pages only when it needs them.

Behaviour matches `fixtures/regression/iterator.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

* `Iterator[T]` has `HasNext() bool` (never advances) and `Next() (T, error)`
  (`ErrExhausted` at the end).
* `ForwardIterator[T]` / `ReverseIterator[T]` copy the slice when created, so
  adding a song later does not change a running iterator.
* `FilterIterator[T]` wraps any `Iterator[T]`. To answer `HasNext` it must
  find the next match, so it keeps that one element buffered until `Next`.
* `PaginatedIterator` reads from any `PageSource`. It fetches nothing when
  created, asks for page *i* only when it needs a song from it, and stops once
  a page says `HasMore == false`. `PagedSongAPI.FetchCount()` proves it.
* **Go note.** Go 1.23 added range-over-func iterators (`iter.Seq`), which
  are the idiomatic form today. This module targets Go 1.22 and shows the
  classic explicit form, which maps one-to-one onto the other languages.

## When to use it

* Several traversals of one collection (forward, backward, filtered).
* Hiding the storage (slice, tree, remote pages) behind one interface.
* Lazy traversal of something expensive, such as a paged HTTP API.

## Trade-offs

* Pro: callers do not depend on the collection's structure; traversals are
  independent; lazy iterators fetch only what is used.
* Con: one more object per traversal; snapshot iterators copy the slice; a
  plain `for i := range s` is simpler when the storage is a slice anyway.
* Not safe for concurrent use: an iterator is a cursor owned by one goroutine.

## API

```go
var ErrExhausted, ErrInvalidPageSize error
type Iterator[T any] interface { HasNext() bool; Next() (T, error) }
func NewForwardIterator[T any](items []T) *ForwardIterator[T]
func NewReverseIterator[T any](items []T) *ReverseIterator[T]
func NewFilterIterator[T any](source Iterator[T], keep func(T) bool) *FilterIterator[T]
func Collect[T any](it Iterator[T]) []T
type Song struct{ Title, Genre string }
type Playlist struct{ ... }  // Add, Size, Songs, Iterator, ReverseIterator, GenreIterator
type SongPage struct{ Items []Song; HasMore bool }
type PageSource interface{ FetchPage(index int) SongPage }
func NewPagedSongAPI(songs []Song, pageSize int) (*PagedSongAPI, error)  // FetchPage, FetchCount
func NewPaginatedIterator(source PageSource) *PaginatedIterator
```

## Usage

```go
p := &iterator.Playlist{}
p.Add("Blue Train", "jazz")
p.Add("Paranoid", "rock")
p.Add("So What", "jazz")
for it := p.GenreIterator("jazz"); it.HasNext(); {
    s, _ := it.Next()
    fmt.Println(s.Title) // Blue Train, So What
}

api, _ := iterator.NewPagedSongAPI(p.Songs(), 2)
all := iterator.Collect[iterator.Song](iterator.NewPaginatedIterator(api)) // api.FetchCount() == 2
```

## Common mistakes

* A `HasNext` that consumes an element (filter iterators especially).
* Starting the reverse walk at `len(s)` instead of `len(s)-1`, or stopping at
  `pos > 0`, which skips the first element.
* Keeping a reference to the caller's slice, so its later changes leak in.
* Loading every page up front, or fetching one more empty page after the last.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./behavioral/iterator/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
