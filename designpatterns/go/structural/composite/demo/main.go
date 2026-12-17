// Command demo runs the Composite lesson and prints each step.
//
// File (a leaf) and Directory (a composite) share one Node interface, so
// Size, FileCount and FindByExtension work the same on one file or a whole
// tree. The demo builds a small project tree, prints its listing and totals,
// and shows the rules Add enforces: no children for files, no cycles, one
// parent per node and unique names per directory.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./structural/composite/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/structural/composite"
)

// must keeps the happy-path setup short; the error paths are shown below.
func must[T any](v T, err error) T {
	if err != nil {
		panic(err)
	}
	return v
}

func main() {
	fmt.Println("== Composite ==")
	root := must(composite.NewDirectory("project"))
	src := must(composite.NewDirectory("src"))
	mainGo := must(composite.NewFile("main.go", 1200))
	utilGo := must(composite.NewFile("util.go", 800))
	readme := must(composite.NewFile("README.md", 300))
	_ = src.Add(mainGo)
	_ = src.Add(utilGo)
	_ = root.Add(src)
	_ = root.Add(readme)

	fmt.Println("Listing() ->")
	for _, line := range root.Listing() {
		fmt.Printf("  %s\n", line)
	}
	// One call on the root recurses through the whole tree.
	fmt.Printf("root Size() -> %d B, FileCount() -> %d\n", root.Size(), root.FileCount())
	fmt.Printf("FindByExtension(go) -> %v\n", root.FindByExtension("go"))
	// Edge case: a leaf answers the same questions as a directory.
	fmt.Printf("readme Size() -> %d B, FileCount() -> %d, FindByExtension(go) -> %v\n",
		readme.Size(), readme.FileCount(), readme.FindByExtension("go"))

	if err := readme.Add(mainGo); err != nil {
		fmt.Printf("readme.Add -> error: %v\n", err)
	}
	if err := src.Add(root); err != nil {
		fmt.Printf("src.Add(root) -> error: %v\n", err)
	}
	other := must(composite.NewDirectory("other"))
	if err := other.Add(mainGo); err != nil {
		fmt.Printf("other.Add(main.go) -> error: %v\n", err)
	}
	if err := src.Add(must(composite.NewFile("main.go", 1))); err != nil {
		fmt.Printf("src.Add(second main.go) -> error: %v\n", err)
	}
	if _, err := composite.NewFile("a/b", 1); err != nil {
		fmt.Printf("NewFile(a/b) -> error: %v\n", err)
	}
	if _, err := composite.NewFile("big.bin", -1); err != nil {
		fmt.Printf("NewFile(big.bin, -1) -> error: %v\n", err)
	}
}
