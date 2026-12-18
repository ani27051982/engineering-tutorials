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

	"tutorials/system-design/databases/replication-read-replicas/internal/scenarios"
)

func main() {
	out := flag.String("out", filepath.Join("tests", "regression", "golden"), "output directory")
	flag.Parse()
	if err := os.MkdirAll(*out, 0o755); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	all := scenarios.All()
	keys := make([]string, 0, len(all))
	for k := range all {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, name := range keys {
		data, err := json.MarshalIndent(all[name], "", "  ")
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		path := filepath.Join(*out, name+".json")
		if err := os.WriteFile(path, append(data, '\n'), 0o644); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		fmt.Println("wrote", path)
	}
}
