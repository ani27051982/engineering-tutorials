// Command golden regenerates the regression golden files.
//
//	go run ./cmd/golden            # writes tests/regression/golden/*.json
//	go run ./cmd/golden -out DIR   # writes somewhere else
//
// Run it only when a behaviour change is intended, then review the diff:
// the whole point of golden files is that changes are visible.
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"sort"

	"tutorials/system-design/caching-layers/cross-region-cache/internal/scenarios"
)

// exit is os.Exit, replaced by a test that checks the failure path.
var exit = os.Exit

func main() {
	out := flag.String("out", filepath.Join("tests", "regression", "golden"), "output directory")
	flag.Parse()
	if err := write(*out); err != nil {
		fmt.Fprintln(os.Stderr, "golden:", err)
		exit(1)
	}
}

func write(dir string) error {
	err := os.MkdirAll(dir, 0o755)
	all := scenarios.All()
	names := make([]string, 0, len(all))
	for name := range all {
		names = append(names, name)
	}
	sort.Strings(names)
	for _, name := range names {
		if err != nil {
			break
		}
		path := filepath.Join(dir, name+".json")
		data, _ := json.MarshalIndent(all[name], "", "  ") // plain maps, structs and numbers always encode
		if err = os.WriteFile(path, append(data, '\n'), 0o644); err == nil {
			fmt.Println("wrote", path)
		}
	}
	return err
}
