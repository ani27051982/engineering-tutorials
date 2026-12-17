// Command demo walks through the trie lesson: inserting words that share
// prefixes, exact search versus prefix search, prefix counts, autocomplete
// and deletion that prunes unused nodes.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/trie/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/trie"
)

func main() {
	fmt.Println("== Trie ==")
	t := trie.New()
	for _, w := range []string{"car", "card", "care", "cat", "dog"} {
		t.Insert(w)
	}
	// Shared prefixes share nodes: "car", "card" and "care" reuse c-a-r.
	fmt.Printf("insert car, card, care, cat, dog -> size %d, nodes %d\n", t.Size(), t.NodeCount())
	fmt.Printf("insert(car) again -> %v (already present)\n", t.Insert("car"))
	fmt.Printf("search(car) -> %v, search(ca) -> %v (a prefix is not a word)\n", t.Search("car"), t.Search("ca"))
	fmt.Printf("startsWith(ca) -> %v, countPrefix(car) -> %d\n", t.StartsWith("ca"), t.CountPrefix("car"))
	fmt.Printf("autocomplete(car) -> %v\n", t.Autocomplete("car"))
	fmt.Printf("delete(card) -> %v, nodes %d, autocomplete(car) -> %v\n", t.Delete("card"), t.NodeCount(), t.Autocomplete("car"))
	// Edge case: deleting a word that is only a prefix changes nothing.
	fmt.Printf("delete(ca) -> %v, size %d\n", t.Delete("ca"), t.Size())
	fmt.Printf("autocomplete(x) -> %v (no match is an empty list, not an error)\n", t.Autocomplete("x"))
}
