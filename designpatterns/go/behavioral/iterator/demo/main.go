// Command demo runs the Iterator lesson and prints each step.
//
// One playlist is walked forwards, backwards and filtered by genre without
// the caller knowing how songs are stored. A PaginatedIterator then walks a
// paged API lazily (pages are fetched only when needed), and the demo shows
// the exhausted and invalid-page-size errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/iterator/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/behavioral/iterator"
)

func titles(songs []iterator.Song) []string {
	out := make([]string, len(songs))
	for i, s := range songs {
		out[i] = s.Title
	}
	return out
}

func main() {
	fmt.Println("== Iterator ==")
	var p iterator.Playlist
	p.Add("Blue in Green", "jazz")
	p.Add("Paranoid Android", "rock")
	p.Add("So What", "jazz")
	p.Add("Karma Police", "rock")

	fmt.Printf("Iterator() -> %v\n", titles(iterator.Collect(p.Iterator())))
	fmt.Printf("ReverseIterator() -> %v\n", titles(iterator.Collect(p.ReverseIterator())))
	fmt.Printf("GenreIterator(jazz) -> %v\n", titles(iterator.Collect(p.GenreIterator("jazz"))))
	// Edge case: a filter that matches nothing is simply empty.
	fmt.Printf("GenreIterator(pop) -> %v\n", titles(iterator.Collect(p.GenreIterator("pop"))))

	// The generic iterators work on any slice, not just songs.
	nums := iterator.NewFilterIterator[int](iterator.NewForwardIterator([]int{1, 2, 3, 4, 5, 6}),
		func(n int) bool { return n%2 == 0 })
	fmt.Printf("FilterIterator(even, 1..6) -> %v\n", iterator.Collect[int](nums))

	// Lazy paging: the iterator asks for the next page only when the current
	// one runs out, so stopping early saves the remaining fetches.
	api, _ := iterator.NewPagedSongAPI(p.Songs(), 2)
	it := iterator.NewPaginatedIterator(api)
	first, _ := it.Next()
	fmt.Printf("PaginatedIterator: first song %q after %d page fetch(es)\n", first.Title, api.FetchCount())
	rest := iterator.Collect[iterator.Song](it)
	fmt.Printf("collect the rest -> %v after %d page fetches\n", titles(rest), api.FetchCount())

	if _, err := it.Next(); err != nil {
		fmt.Printf("Next() past the end -> error: %v\n", err)
	}
	if _, err := iterator.NewPagedSongAPI(nil, 0); err != nil {
		fmt.Printf("NewPagedSongAPI(pageSize 0) -> error: %v\n", err)
	}
}
