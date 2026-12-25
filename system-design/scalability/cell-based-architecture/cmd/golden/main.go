// Command golden writes the results of all worked examples and of the load
// simulation to tests/regression/golden.
//
//	go run ./cmd/golden            # or: make golden
//	go run ./cmd/golden -out DIR   # somewhere else
//
// Run it only when a change of behaviour is intended, and read the diff.
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"path/filepath"

	"tutorials/system-design/scalability/cell-based-architecture/internal/scenarios"
)

func main() {
	out := flag.String("out", filepath.Join("tests", "regression", "golden"), "output directory")
	flag.Parse()
	if err := write(*out); err != nil {
		fmt.Fprintln(os.Stderr, "golden:", err)
		os.Exit(1)
	}
}

func write(dir string) error {
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	for _, name := range scenarios.Names {
		// The results are plain structs of numbers and text: Marshal cannot fail.
		data, _ := json.MarshalIndent(scenarios.Run(name), "", "  ")
		path := filepath.Join(dir, name+".json")
		if err := os.WriteFile(path, append(data, '\n'), 0o644); err != nil {
			return err
		}
		fmt.Println("wrote", path)
	}
	return nil
}
