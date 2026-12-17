// Command demo walks through the dynamic array lesson: pushes that double the
// capacity, reads and writes by index, inserts and removes that shift
// elements, and the error value returned for a bad index.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/array/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/array"
)

func main() {
	fmt.Println("== Dynamic array ==")
	a := array.New[int]()
	fmt.Printf("new -> %v (size %d, capacity %d)\n", a.ToSlice(), a.Size(), a.Capacity())

	// The fifth push finds the array full, so capacity doubles from 4 to 8.
	for _, x := range []int{10, 20, 30, 40, 50} {
		a.Push(x)
	}
	fmt.Printf("push 10, 20, 30, 40, 50 -> %v (size %d, capacity %d)\n", a.ToSlice(), a.Size(), a.Capacity())

	v, _ := a.Get(2)
	fmt.Printf("get(2) -> %d\n", v)
	_ = a.Set(2, 33)
	fmt.Printf("set(2, 33) -> %v\n", a.ToSlice())

	// Insert and Remove shift every element after the position: O(n - i).
	_ = a.Insert(0, 5)
	fmt.Printf("insert(0, 5) -> %v\n", a.ToSlice())
	removed, _ := a.Remove(3)
	fmt.Printf("remove(3) -> %d, array %v\n", removed, a.ToSlice())
	fmt.Printf("indexOf(40) -> %d, indexOf(99) -> %d\n", a.IndexOf(40), a.IndexOf(99))

	// Edge case: inserting at index == size appends.
	_ = a.Insert(a.Size(), 60)
	fmt.Printf("insert(size, 60) -> %v (capacity %d, never shrinks)\n", a.ToSlice(), a.Capacity())

	// Errors are values: the call returns an error instead of panicking.
	if _, err := a.Get(99); err != nil {
		fmt.Printf("get(99) -> error: %v\n", err)
	}
}
