// Unit tests for iterator.go in the iterator package.
//
// Author: Animesh Kumar Dubey

package iterator_test

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/iterator"
)

func makePlaylist() *iterator.Playlist {
	p := &iterator.Playlist{}
	p.Add("Blue Train", "jazz")
	p.Add("Paranoid", "rock")
	p.Add("So What", "jazz")
	return p
}

func titles(it iterator.Iterator[iterator.Song]) []string {
	out := []string{}
	for _, s := range iterator.Collect(it) {
		out = append(out, s.Title)
	}
	return out
}

func songs(n int) []iterator.Song {
	out := make([]iterator.Song, n)
	for i := range out {
		out[i] = iterator.Song{Title: "T" + string(rune('0'+i)), Genre: "pop"}
	}
	return out
}

func TestForwardAndReverse(t *testing.T) {
	if got := titles(makePlaylist().Iterator()); !reflect.DeepEqual(got, []string{"Blue Train", "Paranoid", "So What"}) {
		t.Fatalf("forward = %v", got)
	}
	if got := titles(makePlaylist().ReverseIterator()); !reflect.DeepEqual(got, []string{"So What", "Paranoid", "Blue Train"}) {
		t.Fatalf("reverse = %v", got)
	}
}

func TestNextOnExhaustedIteratorFailsAndStaysExhausted(t *testing.T) {
	it := iterator.NewForwardIterator([]int{1})
	if v, err := it.Next(); v != 1 || err != nil {
		t.Fatalf("Next = %v, %v", v, err)
	}
	for i := 0; i < 2; i++ {
		if _, err := it.Next(); !errors.Is(err, iterator.ErrExhausted) {
			t.Fatalf("err = %v", err)
		}
	}
	if it.HasNext() {
		t.Fatal("HasNext after exhaustion")
	}
}

func TestEmptyCollections(t *testing.T) {
	empty := &iterator.Playlist{}
	for _, it := range []iterator.Iterator[iterator.Song]{empty.Iterator(), empty.ReverseIterator(), empty.GenreIterator("jazz")} {
		if it.HasNext() {
			t.Fatal("HasNext on empty")
		}
		if _, err := it.Next(); !errors.Is(err, iterator.ErrExhausted) {
			t.Fatalf("err = %v", err)
		}
	}
}

func TestHasNextIsIdempotent(t *testing.T) {
	it := makePlaylist().GenreIterator("jazz")
	for i := 0; i < 5; i++ {
		if !it.HasNext() {
			t.Fatal("HasNext false")
		}
	}
	if s, _ := it.Next(); s.Title != "Blue Train" {
		t.Fatalf("got %v", s)
	}
	_ = it.HasNext()
	if s, _ := it.Next(); s.Title != "So What" {
		t.Fatalf("got %v", s)
	}
	if it.HasNext() {
		t.Fatal("HasNext at end")
	}
}

func TestGenreWithNoMatchIsEmpty(t *testing.T) {
	it := makePlaylist().GenreIterator("blues")
	if it.HasNext() {
		t.Fatal("HasNext")
	}
	if _, err := it.Next(); !errors.Is(err, iterator.ErrExhausted) {
		t.Fatalf("err = %v", err)
	}
}

func TestFilterWrapsAnyIterator(t *testing.T) {
	evens := iterator.NewFilterIterator[int](iterator.NewReverseIterator([]int{1, 2, 3, 4, 5, 6}), func(n int) bool { return n%2 == 0 })
	if got := iterator.Collect[int](evens); !reflect.DeepEqual(got, []int{6, 4, 2}) {
		t.Fatalf("got %v", got)
	}
}

func TestIteratorIsASnapshot(t *testing.T) {
	p := makePlaylist()
	it := p.Iterator()
	p.Add("Late addition", "pop")
	if got := titles(it); len(got) != 3 {
		t.Fatalf("got %v", got)
	}
	if p.Size() != 4 {
		t.Fatalf("size %d", p.Size())
	}
}

func TestPagedAPIPagesAndCounts(t *testing.T) {
	api, err := iterator.NewPagedSongAPI(songs(5), 2)
	if err != nil {
		t.Fatal(err)
	}
	page := api.FetchPage(2)
	if len(page.Items) != 1 || page.Items[0].Title != "T4" || page.HasMore {
		t.Fatalf("page 2 = %+v", page)
	}
	if !api.FetchPage(0).HasMore {
		t.Fatal("page 0 should say HasMore")
	}
	if api.FetchPage(9).HasMore || api.FetchCount() != 3 {
		t.Fatalf("count = %d", api.FetchCount())
	}
}

func TestPagedAPIRejectsPageSizeBelowOne(t *testing.T) {
	if _, err := iterator.NewPagedSongAPI(nil, 0); !errors.Is(err, iterator.ErrInvalidPageSize) {
		t.Fatalf("err = %v", err)
	}
}

func TestPaginatedIteratorIsLazy(t *testing.T) {
	api, _ := iterator.NewPagedSongAPI(songs(5), 2)
	it := iterator.NewPaginatedIterator(api)
	if api.FetchCount() != 0 {
		t.Fatal("constructor fetched")
	}
	it.Next()
	it.Next()
	if api.FetchCount() != 1 {
		t.Fatalf("after two songs: %d fetches", api.FetchCount())
	}
	it.HasNext()
	if api.FetchCount() != 2 {
		t.Fatalf("after HasNext: %d fetches", api.FetchCount())
	}
	if got := titles(it); !reflect.DeepEqual(got, []string{"T2", "T3", "T4"}) {
		t.Fatalf("rest = %v", got)
	}
	if _, err := it.Next(); !errors.Is(err, iterator.ErrExhausted) || api.FetchCount() != 3 {
		t.Fatalf("err = %v, fetches = %d", err, api.FetchCount())
	}
}

func TestPaginatedIteratorFetchesOnceForAnEmptyAPI(t *testing.T) {
	api, _ := iterator.NewPagedSongAPI(nil, 3)
	it := iterator.NewPaginatedIterator(api)
	if it.HasNext() || it.HasNext() || api.FetchCount() != 1 {
		t.Fatalf("fetches = %d", api.FetchCount())
	}
}

// gappySource returns an empty first page that still says HasMore.
type gappySource struct{ api *iterator.PagedSongAPI }

func (g gappySource) FetchPage(i int) iterator.SongPage {
	p := g.api.FetchPage(i)
	if i == 0 {
		return iterator.SongPage{HasMore: true}
	}
	return p
}

func TestPaginatedIteratorSkipsEmptyPagesThatSayHasMore(t *testing.T) {
	api, _ := iterator.NewPagedSongAPI(songs(3), 2)
	if got := titles(iterator.NewPaginatedIterator(gappySource{api})); !reflect.DeepEqual(got, []string{"T2"}) {
		t.Fatalf("got %v", got)
	}
}
