# Distributed-cache lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast.
GO ?= go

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

# The demo: node a on 127.0.0.1:18008, the others on ports the OS picks.
# Part 1 is client-side replication and cache-aside, part 2 is cluster mode
# (replication, failure detection, failover, warm join). Finishes on its own.
run:
	$(GO) run ./cmd/cluster -quiet

# Start the cluster-mode nodes (node a on 127.0.0.1:18008) and keep them up,
# with GET /metrics and JSON request logs (Ctrl-C to stop).
serve:
	$(GO) run ./cmd/cluster -serve -no-demo

# Simulation table (virtual clock, deterministic) plus a short real HTTP run.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored)
# and checks that it starts, stores and serves a key and answers GET /metrics.
SERVE_PREP = $(GO) build -o bin/cluster ./cmd/cluster
SERVE_CMD = bin/cluster -serve -no-demo -quiet -addr 127.0.0.1:18008
SERVE_BASE = http://127.0.0.1:18008
SERVE_URL = $(SERVE_BASE)/metrics

# run-all: the demo, then a smoke check of the server: start it in the
# background, try for up to 20 s until node a stores a key it is the primary
# of (it does once it has the server's first cluster map, epoch 1), GET the
# key, check that /metrics counted the hit, print OK, then stop it (the trap
# kills it however the recipe ends). It refuses to start if
# something already answers on that address, so it never checks the wrong
# server.
run-all:
	$(GO) run ./cmd/cluster -quiet
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 5 -X PUT --data smoke "$(SERVE_BASE)/cache/user:0?version=1&ttl_ms=60000&epoch=1"; then \
	    curl -fs --max-time 5 "$(SERVE_BASE)/cache/user:0" | grep -q '^smoke$$' || { echo "run-all: GET /cache/user:0 did not return the value" >&2; exit 1; }; \
	    curl -fs --max-time 2 "$(SERVE_URL)" | grep -q '^dcache_ops_total{op="get",result="hit"} 1$$' || { echo "run-all: /metrics did not count the hit" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), stored and served /cache/user:0 and counted the hit"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before it stored a key" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: the server at $(SERVE_BASE) stored no key within 20 s" >&2; exit 1
