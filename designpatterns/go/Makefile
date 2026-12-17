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
#   * Every pattern has a runnable demo in <pattern>/demo/main.go (a library
#     package cannot hold func main). Run one with
#     `go run ./behavioral/state/demo`, or all of them with `make run-all`.

GO ?= go
PATTERNS := ./creational/... ./structural/... ./behavioral/... ./microservices/...

.PHONY: test test-unit test-integration test-regression vet fmt race run-all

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

# run-all runs every pattern demo (each package whose import path ends in
# /demo), printing "==> <package>" first, and stops at the first failure.
run-all:
	@pkgs="$$($(GO) list ./... | grep '/demo$$')"; \
	test -n "$$pkgs" || { echo "run-all: no demo packages found" >&2; exit 1; }; \
	for pkg in $$pkgs; do \
		echo "==> $$pkg"; \
		$(GO) run $$pkg || exit 1; \
	done
