// Runnable examples for the trie package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package trie_test

import (
	"fmt"

	"tutorials/dsa/datastructures/trie"
)

// Example stores a few words and queries them by prefix.
func Example() {
	tr := trie.New()
	for _, w := range []string{"tea", "ten", "team", "to", "Tom"} {
		tr.Insert(w)
	}
	fmt.Println(tr.Autocomplete("te"), tr.CountPrefix("t"), tr.Search("te"))
	fmt.Println(tr.Autocomplete(""))

	tr.Delete("team")
	fmt.Println(tr.StartsWith("tea"), tr.StartsWith("team"))
	// Output:
	// [tea team ten] 4 false
	// [Tom tea team ten to]
	// true false
}
