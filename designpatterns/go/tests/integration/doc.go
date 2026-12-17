// Package integration holds tests in which two or more patterns work
// together. Every test file carries the build tag `integration`, so they run
// only with `go test -tags integration ./tests/integration/...` (make
// test-integration). This untagged file keeps the package non-empty, so a
// plain `go test ./...` or `go vet ./...` sees a valid package with no tests
// instead of failing on "build constraints exclude all Go files".
//
// Author: Animesh Kumar Dubey
package integration
