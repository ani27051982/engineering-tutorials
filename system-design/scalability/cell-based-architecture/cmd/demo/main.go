// Command demo runs every worked example, prints its tables and checks the
// claims that the README makes about them. It uses a virtual clock and fixed
// seeds, so it prints the same every time. It ends with status 1 if a claim
// does not hold.
//
//	go run ./cmd/demo          # or: make demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"os"

	"tutorials/system-design/scalability/cell-based-architecture/internal/scenarios"
)

func main() {
	failed := 0
	// The last name is the load simulation, which has a command of its own.
	for _, name := range scenarios.Names[:len(scenarios.Names)-1] {
		failed += scenarios.Report(os.Stdout, name, scenarios.Run(name))
	}
	if failed > 0 {
		os.Exit(1)
	}
}
