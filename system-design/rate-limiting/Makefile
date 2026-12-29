# Same targets as every other folder in the repo (see ../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast.
#
# Author: Animesh Kumar Dubey
GO ?= go
PORT ?= 18002

.PHONY: test-unit test-integration test-regression test golden run serve run-all load-test

test-unit:
	$(GO) vet -tags "integration regression" ./...
	$(GO) test -count=1 ./...

test-integration:
	$(GO) test -count=1 -tags integration ./tests/integration/

test-regression:
	$(GO) test -count=1 -tags regression ./tests/regression/

test: test-unit test-integration test-regression

# Regenerate tests/regression/golden/*.json (only when a change is intended).
golden:
	$(GO) run ./cmd/golden

# Run the demo: every single-node limiter in turn, one line per step
# (finishes on its own).
run:
	$(GO) run ./cmd/demo

# Start the gateway node (hierarchical limits, /metrics) on 127.0.0.1:$(PORT)
# until Ctrl-C. -fault-injection adds POST /admin/store, which takes the
# simulated store down (for the demo in the README only).
serve:
	$(GO) run ./cmd/server -addr 127.0.0.1:$(PORT) -fault-injection

# Run the demo, then start the gateway on 127.0.0.1:$(PORT), check /health,
# one API call and /metrics on it, and stop it. Fails if a check fails or if
# something else already holds the port.
run-all:
	$(GO) run ./cmd/demo
	$(GO) run ./cmd/server -addr 127.0.0.1:$(PORT) -smoke

# Deterministic virtual-clock simulation (same numbers as the golden files),
# then a short real HTTP run on a free port that checks correctness only.
load-test:
	$(GO) run ./cmd/loadtest
