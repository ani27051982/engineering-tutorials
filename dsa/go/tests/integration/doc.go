// Package integration holds tests that use two or more topics together.
//
// Every test file in this folder starts with the build constraint
//
//	//go:build integration
//
// so the tests only run with `go test -tags integration ./tests/integration/...`
// (or `make test-integration`). This file has no constraint on purpose: it
// keeps the folder a valid package when no tag is set, so `go vet ./...` and
// `go build ./...` report "no test files" instead of an error.
package integration
