// Command demo runs every worked example of the lesson in turn (routing
// and hot reload, authentication and key rotation, rate limiting,
// resilience, caching and aggregation), prints what happened and checks
// each result against its golden file, so a broken example fails
// make run-all.
//
//	go run ./cmd/demo                 # every example
//	go run ./cmd/demo resilience      # one example
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"reflect"

	"tutorials/system-design/patterns/api-gateway/internal/scenarios"
)

func main() {
	names := scenarios.Names
	if len(os.Args) > 1 {
		names = os.Args[1:]
	}
	failed := 0
	for i, name := range names {
		value := scenarios.Run(name)
		data, _ := json.MarshalIndent(value, "", "  ")
		fmt.Printf("== %d. %s\n%s\n", i+1, name, data)
		raw, err := os.ReadFile(filepath.Join("tests", "regression", "golden", name+".json"))
		if err != nil {
			fmt.Printf("-- no golden file for %s (run make golden)\n\n", name)
			continue
		}
		var want, got any
		_ = json.Unmarshal(raw, &want)
		_ = json.Unmarshal(data, &got)
		if reflect.DeepEqual(want, got) {
			fmt.Printf("-- %s matches tests/regression/golden/%s.json\n\n", name, name)
		} else {
			fmt.Printf("-- %s DIFFERS from its golden file\n\n", name)
			failed++
		}
	}
	if failed > 0 {
		os.Exit(1)
	}
}
