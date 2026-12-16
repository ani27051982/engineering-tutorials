// Package regression holds the regression suite:
//
//  1. every case of the shared JSON fixtures in ../fixtures/regression
//     (relative to the language folder), which all six languages must agree
//     on, and
//  2. named tests for bugs that are easy to reintroduce.
//
// Every test file in this folder starts with the build constraint
//
//	//go:build regression
//
// so the suite only runs with `go test -tags regression ./tests/regression/...`
// (or `make test-regression`). This file has no constraint on purpose: it
// keeps the folder a valid package when no tag is set.
package regression
