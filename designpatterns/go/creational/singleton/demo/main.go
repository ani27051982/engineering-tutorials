// Command demo runs the Singleton lesson and prints each step.
//
// It shows that many goroutines asking for the config at the same time still
// get one shared *AppConfig (sync.Once ran the constructor once), that a value
// set through one reference is visible through every other, and what Get
// returns for a key nobody set.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./creational/singleton/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"sync"

	"tutorials/designpatterns/creational/singleton"
)

func main() {
	fmt.Println("== Singleton ==")

	// The very first use happens in 8 goroutines at once: this is exactly the
	// race a plain `if instance == nil` check gets wrong.
	const workers = 8
	got := make([]*singleton.AppConfig, workers)
	var wg sync.WaitGroup
	for i := range got {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			got[i] = singleton.Instance()
		}(i)
	}
	wg.Wait()
	same := true
	for _, c := range got {
		same = same && c == got[0]
	}
	fmt.Printf("%d goroutines call Instance() -> same pointer: %v, constructor ran %d time(s)\n",
		workers, same, singleton.CreatedCount())

	cfg := singleton.Instance()
	fmt.Printf("Keys() -> %v (the defaults)\n", cfg.Keys())

	// Set through one reference, read through a fresh Instance() call: both
	// names point at the same object, which is the whole point (and the danger).
	cfg.Set("log.level", "debug")
	level, _ := singleton.Instance().Get("log.level")
	fmt.Printf("cfg.Set(log.level, debug); Instance().Get(log.level) -> %q\n", level)

	// Edge case: a key that was never set is reported, not invented.
	if v, ok := cfg.Get("db.url"); !ok {
		fmt.Printf("Get(db.url) -> not found (value %q, ok %v)\n", v, ok)
	}
	fmt.Printf("CreatedCount() after all calls -> %d\n", singleton.CreatedCount())
}
