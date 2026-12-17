// Package regression holds the regression suite:
//
//  1. every case of the shared JSON fixtures in dsa/fixtures/regression
//     (datastructures/<topic>.json and algorithms/<category>.json), which all
//     six languages must agree on, one test file per fixture file
//     (datastructures_<topic>_fixture_test.go,
//     algorithms_<category>_fixture_test.go), and
//  2. named tests for bugs that are easy to reintroduce
//     (datastructures_bugs_test.go, algorithms_bugs_test.go, and one
//     *_bugs_test.go per later lesson).
//
// Shared helpers (fixture loader, op-script replayer, sorting fixture runner,
// deadline guard) live in helpers_test.go; new lessons call them and never
// need to edit them.
//
// Every test file in this folder starts with the build constraint
//
//	//go:build regression
//
// so the suite only runs with `go test -tags regression ./tests/regression/...`
// (or `make test-regression`). This file has no constraint on purpose: it
// keeps the folder a valid package when no tag is set.
//
// Author: Animesh Kumar Dubey
package regression
