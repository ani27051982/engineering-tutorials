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

.PHONY: test test-unit test-integration test-regression vet fmt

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
