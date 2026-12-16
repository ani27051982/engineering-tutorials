# Makefile for the Go design-pattern tutorials.
#
# The four test targets are identical in every language folder of the repo
# (see CONTRIBUTING.md). Go-specific notes:
#   * Unit tests live next to the code (*_test.go), the Go idiom, so
#     `test-unit` runs the pattern packages only.
#   * Integration and regression tests sit under tests/ and are guarded by the
#     build tags `integration` and `regression`, so a plain `go test ./...`
#     never runs them by accident.
#   * -count=1 disables the test cache: Go does not notice when a fixture JSON
#     file outside the module changes, so a cached "ok" could be stale.

GO ?= go
PATTERNS := ./creational/... ./structural/... ./behavioral/... ./microservices/...

.PHONY: test test-unit test-integration test-regression vet fmt race

test: test-unit test-integration test-regression

test-unit:
	$(GO) test -count=1 $(PATTERNS)

test-integration:
	$(GO) test -count=1 -tags integration ./tests/integration/...

test-regression:
	$(GO) test -count=1 -tags regression ./tests/regression/...

# vet every package, including the tag-guarded test packages.
vet:
	$(GO) vet ./...
	$(GO) vet -tags integration,regression ./...

# fmt fails if any file is not gofmt-formatted.
fmt:
	test -z "`gofmt -l .`" || (gofmt -l . && exit 1)

# race runs every suite under the race detector (needs cgo); optional, not
# part of `make test`, but useful after touching the concurrent patterns.
race:
	$(GO) test -count=1 -race -tags integration,regression ./...
