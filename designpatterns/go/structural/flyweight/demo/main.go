// Command demo runs the Flyweight lesson and prints each step.
//
// Every tree keeps only its own x and y (extrinsic state) and a pointer to a
// shared *TreeType (intrinsic state). The demo plants six trees of two kinds,
// shows that the factory made only two TreeType values and that equal kinds
// share one pointer, prints the memory estimate, and shows the blank-field
// error.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./structural/flyweight/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/structural/flyweight"
)

func main() {
	fmt.Println("== Flyweight ==")
	forest := flyweight.NewForest(nil) // nil: the forest makes its own factory
	plant := func(x, y int, name, color, texture string) flyweight.Tree {
		t, err := forest.PlantTree(x, y, name, color, texture)
		if err != nil {
			fmt.Printf("PlantTree -> error: %v\n", err)
		}
		return t
	}
	a := plant(1, 2, "oak", "green", "rough-bark")
	plant(5, 8, "pine", "dark-green", "needles")
	b := plant(3, 4, "oak", "green", "rough-bark")
	plant(9, 1, "oak", "green", "rough-bark")
	plant(7, 7, "pine", "dark-green", "needles")
	plant(0, 6, "oak", "green", "rough-bark")

	fmt.Printf("planted %d trees -> %d tree types\n", forest.TreeCount(), forest.TypeCount())
	// The key point: two oaks at different places share one *TreeType.
	fmt.Printf("oak at (1,2) and oak at (3,4) share one TreeType: %v\n", a.Type() == b.Type())
	for _, line := range forest.Draw()[:2] {
		fmt.Printf("Draw -> %s\n", line)
	}
	m := forest.MemoryEstimate()
	fmt.Printf("MemoryEstimate -> with flyweight %d B, without %d B, saved %d B\n",
		m.WithFlyweight, m.WithoutFlyweight, m.Saved)

	// Edge case: two forests can share one factory, so types are shared too.
	other := flyweight.NewForest(forest.Factory())
	_, _ = other.PlantTree(4, 4, "pine", "dark-green", "needles")
	fmt.Printf("second forest on the same factory -> %d tree, factory still has %d types\n",
		other.TreeCount(), other.TypeCount())

	plant(2, 2, "birch", " ", "smooth")
	fmt.Printf("after the failed plant -> %d trees, %d types (nothing added)\n", forest.TreeCount(), forest.TypeCount())
}
