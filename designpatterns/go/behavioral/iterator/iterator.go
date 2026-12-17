// Package iterator shows the Iterator pattern: walk a collection without
// knowing how it is stored.
//
//   - Iterator[T] is the interface: HasNext never advances, Next returns the
//     next element or ErrExhausted.
//   - ForwardIterator and ReverseIterator walk any slice (copied on creation).
//   - FilterIterator wraps another iterator and yields only matches.
//   - Playlist is the aggregate: it hands out iterators instead of its slice.
//   - PaginatedIterator walks a PageSource (PagedSongAPI is a fake paged web
//     API), fetching a page only when it needs the next song.
//
// Go 1.23 added range-over-func iterators (iter.Seq); this module targets
// Go 1.22 and shows the classic explicit form, which is also what you write
// in most other languages.
//
// Behaviour matches fixtures/regression/iterator.json. Not safe for
// concurrent use: an iterator is a cursor owned by one goroutine.
//
// Author: Animesh Kumar Dubey
package iterator

import (
	"errors"
	"fmt"
)

// ErrExhausted is returned by Next when no element is left.
var ErrExhausted = errors.New("iterator: exhausted")

// ErrInvalidPageSize is returned by NewPagedSongAPI for a page size below 1.
var ErrInvalidPageSize = errors.New("iterator: page size must be at least 1")

// Iterator walks a sequence of T.
type Iterator[T any] interface {
	// HasNext reports whether Next would return an element. It never advances.
	HasNext() bool
	// Next returns the next element and advances, or ErrExhausted at the end.
	Next() (T, error)
}

// ForwardIterator walks a slice from first to last.
type ForwardIterator[T any] struct {
	items []T
	pos   int
}

// NewForwardIterator copies items, so later changes to the slice do not leak in.
func NewForwardIterator[T any](items []T) *ForwardIterator[T] {
	return &ForwardIterator[T]{items: append([]T(nil), items...)}
}

// HasNext reports whether an element is left.
func (it *ForwardIterator[T]) HasNext() bool { return it.pos < len(it.items) }

// Next returns the next element.
func (it *ForwardIterator[T]) Next() (T, error) {
	var zero T
	if !it.HasNext() {
		return zero, ErrExhausted
	}
	item := it.items[it.pos]
	it.pos++
	return item, nil
}

// ReverseIterator walks a slice from last to first.
type ReverseIterator[T any] struct {
	items []T
	pos   int // index of the next element; -1 means exhausted
}

// NewReverseIterator copies items and starts at the last one.
func NewReverseIterator[T any](items []T) *ReverseIterator[T] {
	cp := append([]T(nil), items...)
	// len-1, not len: starting one past the end is the classic off-by-one.
	return &ReverseIterator[T]{items: cp, pos: len(cp) - 1}
}

// HasNext reports whether an element is left.
func (it *ReverseIterator[T]) HasNext() bool { return it.pos >= 0 }

// Next returns the next element, walking backwards.
func (it *ReverseIterator[T]) Next() (T, error) {
	var zero T
	if !it.HasNext() {
		return zero, ErrExhausted
	}
	item := it.items[it.pos]
	it.pos--
	return item, nil
}

// FilterIterator yields the elements of a source iterator that match a
// predicate. To answer HasNext it must find the next match, so it keeps that
// one element buffered until Next returns it; without the buffer, HasNext
// would swallow a match.
type FilterIterator[T any] struct {
	source    Iterator[T]
	keep      func(T) bool
	buffered  T
	hasBuffer bool
}

// NewFilterIterator wraps source; keep decides which elements pass.
func NewFilterIterator[T any](source Iterator[T], keep func(T) bool) *FilterIterator[T] {
	return &FilterIterator[T]{source: source, keep: keep}
}

// HasNext looks ahead (once) to the next match.
func (it *FilterIterator[T]) HasNext() bool {
	for !it.hasBuffer && it.source.HasNext() {
		candidate, err := it.source.Next()
		if err != nil {
			return false // a source that lies about HasNext ends the walk
		}
		if it.keep(candidate) {
			it.buffered, it.hasBuffer = candidate, true
		}
	}
	return it.hasBuffer
}

// Next returns the next matching element.
func (it *FilterIterator[T]) Next() (T, error) {
	var zero T
	if !it.HasNext() {
		return zero, ErrExhausted
	}
	item := it.buffered
	it.buffered, it.hasBuffer = zero, false
	return item, nil
}

// Song is one playlist entry.
type Song struct {
	Title string
	Genre string
}

// Playlist is the aggregate: it owns songs and creates iterators over them.
// The zero value is an empty playlist.
type Playlist struct {
	songs []Song
}

// Add appends a song and returns it.
func (p *Playlist) Add(title, genre string) Song {
	s := Song{Title: title, Genre: genre}
	p.songs = append(p.songs, s)
	return s
}

// Size returns the number of songs.
func (p *Playlist) Size() int { return len(p.songs) }

// Songs returns a copy of the songs in insertion order.
func (p *Playlist) Songs() []Song { return append([]Song(nil), p.songs...) }

// Iterator walks the songs in insertion order, over a snapshot.
func (p *Playlist) Iterator() Iterator[Song] { return NewForwardIterator(p.songs) }

// ReverseIterator walks the songs from last to first.
func (p *Playlist) ReverseIterator() Iterator[Song] { return NewReverseIterator(p.songs) }

// GenreIterator walks the songs of one genre in insertion order.
func (p *Playlist) GenreIterator(genre string) Iterator[Song] {
	return NewFilterIterator(p.Iterator(), func(s Song) bool { return s.Genre == genre })
}

// SongPage is one page returned by a paged source.
type SongPage struct {
	Items   []Song
	HasMore bool
}

// PageSource is anything that serves songs page by page.
type PageSource interface {
	FetchPage(index int) SongPage
}

// PagedSongAPI is a fake paged web API. FetchCount counts calls, which is how
// the tests prove that PaginatedIterator is lazy.
type PagedSongAPI struct {
	songs    []Song
	pageSize int
	fetches  int
}

// NewPagedSongAPI serves songs in pages of pageSize.
func NewPagedSongAPI(songs []Song, pageSize int) (*PagedSongAPI, error) {
	if pageSize < 1 {
		return nil, fmt.Errorf("%w: %d", ErrInvalidPageSize, pageSize)
	}
	return &PagedSongAPI{songs: append([]Song(nil), songs...), pageSize: pageSize}, nil
}

// FetchPage returns songs [index*k, (index+1)*k). Each call counts as one
// network round trip.
func (a *PagedSongAPI) FetchPage(index int) SongPage {
	a.fetches++
	start := min(index*a.pageSize, len(a.songs))
	end := min(start+a.pageSize, len(a.songs))
	return SongPage{
		Items:   append([]Song(nil), a.songs[start:end]...),
		HasMore: (index+1)*a.pageSize < len(a.songs),
	}
}

// FetchCount returns how many pages were fetched so far.
func (a *PagedSongAPI) FetchCount() int { return a.fetches }

// PaginatedIterator walks every song of a PageSource. Nothing is fetched on
// creation; a page is fetched only when a song that is not loaded yet is
// needed, and never after a page said HasMore is false.
type PaginatedIterator struct {
	source   PageSource
	page     []Song
	pos      int
	nextPage int
	hasMore  bool
}

// NewPaginatedIterator iterates over source lazily.
func NewPaginatedIterator(source PageSource) *PaginatedIterator {
	return &PaginatedIterator{source: source, hasMore: true}
}

func (it *PaginatedIterator) ensureLoaded() {
	// for, not if: an empty page that still says HasMore must not end the walk.
	for it.pos >= len(it.page) && it.hasMore {
		p := it.source.FetchPage(it.nextPage)
		it.nextPage++
		it.page, it.pos, it.hasMore = p.Items, 0, p.HasMore
	}
}

// HasNext reports whether a song is left, fetching the next page if needed.
func (it *PaginatedIterator) HasNext() bool {
	it.ensureLoaded()
	return it.pos < len(it.page)
}

// Next returns the next song.
func (it *PaginatedIterator) Next() (Song, error) {
	if !it.HasNext() {
		return Song{}, ErrExhausted
	}
	s := it.page[it.pos]
	it.pos++
	return s, nil
}

// Collect drains it into a slice: a small helper for callers and tests.
func Collect[T any](it Iterator[T]) []T {
	var out []T
	for it.HasNext() {
		v, err := it.Next()
		if err != nil {
			break
		}
		out = append(out, v)
	}
	return out
}
