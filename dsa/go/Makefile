# Makefile for the Go DSA tutorials.
#
# The four test targets are identical in every language folder of the repo
# (see CONTRIBUTING.md). Go-specific notes:
#   * Unit tests live next to the code (*_test.go), so `test-unit` runs the
#     topic packages only.
#   * Integration and regression tests are guarded by build tags, so a plain
#     `go test ./...` never runs them by accident.
#   * -count=1 disables the test cache: Go does not notice when a fixture JSON
#     file outside the package changes, so a cached "ok" could be stale.

GO ?= go
TOPICS := ./datastructures/... ./algorithms/...

.PHONY: test test-unit test-integration test-regression vet fmt run-all

test: test-unit test-integration test-regression

test-unit:
	$(GO) test -count=1 $(TOPICS)

test-integration:
	$(GO) test -count=1 -tags integration ./tests/integration/...

test-regression:
	$(GO) test -count=1 -tags regression ./tests/regression/...

# vet every package, including the tag-guarded test packages.
vet:
	$(GO) vet ./...
	$(GO) vet -tags integration,regression ./...

# fmt lists files that are not gofmt-formatted and fails if there are any.
fmt:
	test -z "`gofmt -l .`" || (gofmt -l . && exit 1)

# run-all runs every lesson's demo and stops at the first one that fails.
# Go cannot put a runnable main in a library package, so each lesson keeps
# its demo in <lesson>/demo/main.go (package main); run a single one with
# `go run ./<path>/demo`, for example `go run ./datastructures/array/demo`.
run-all:
	@set -e; for pkg in $$($(GO) list ./... | grep '/demo$$'); do \
		echo "==> $$pkg"; \
		$(GO) run $$pkg; \
	done
