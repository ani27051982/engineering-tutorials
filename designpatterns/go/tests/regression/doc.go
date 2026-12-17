// Package regression replays the shared JSON fixtures in
// ../fixtures/regression (relative to the language folder) and holds named
// tests for bugs that are easy to reintroduce. Test files carry the build
// tag `regression` and run with `make test-regression`. This untagged file
// keeps the package valid for a plain `go test ./...` / `go vet ./...`.
//
// Author: Animesh Kumar Dubey
package regression
