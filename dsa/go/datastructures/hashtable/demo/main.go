// Command demo walks through the hash table lesson: separate chaining and
// linear probing side by side, with colliding keys, updates, removal, growth
// at the load factor and the missing-key error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/hashtable/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/hashtable"
)

// table is the API both hash tables share, so the demo runs the same script
// on each and the output can be compared line by line.
type table interface {
	Put(key, value int) bool
	Get(key int) (int, error)
	Contains(key int) bool
	Remove(key int) bool
	Size() int
	Capacity() int
	Keys() []int
}

func main() {
	run("Hash table: separate chaining", hashtable.NewChaining())
	fmt.Println()
	run("Hash table: linear probing", hashtable.NewLinearProbing())
}

func run(title string, h table) {
	fmt.Printf("== %s ==\n", title)
	// 1, 9 and 17 all land in bucket 1 of 8: a deliberate collision.
	for _, k := range []int{1, 9, 17} {
		h.Put(k, k*100)
	}
	fmt.Printf("put 1, 9, 17 (same bucket mod 8) -> keys %v (size %d, capacity %d)\n", h.Keys(), h.Size(), h.Capacity())
	v, _ := h.Get(9)
	fmt.Printf("get(9) -> %d\n", v)
	fmt.Printf("put(9, 999) -> new key? %v, get(9) -> %d\n", h.Put(9, 999), must(h.Get(9)))
	fmt.Printf("remove(1) -> %v, contains(17) -> %v (still reachable after removal)\n", h.Remove(1), h.Contains(17))
	// Growing to the load factor doubles the buckets and rehashes every key.
	for k := 20; k < 26; k++ {
		h.Put(k, k)
	}
	fmt.Printf("put 20..25 -> size %d, capacity %d\n", h.Size(), h.Capacity())
	fmt.Printf("remove(42) missing -> %v\n", h.Remove(42))
	if _, err := h.Get(42); err != nil {
		fmt.Printf("get(42) -> error: %v\n", err)
	}
}

func must(v int, err error) int {
	if err != nil {
		panic(err)
	}
	return v
}
