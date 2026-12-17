# Cache stampede protection lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod), so it does not depend on its depth in the repo.
GO ?= go
ADDR = 127.0.0.1:18114

.PHONY: test-unit test-integration test-regression test golden run demo run-all load-test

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

# Run the service on $(ADDR): 4 app instances in one process, a sharded
# cache, a lease service and a fake database whose reads take 200 ms
# (Ctrl-C drains and stops it). Try
#   curl 'http://$(ADDR)/items/item-1?mode=lease'
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example in turn, then a stampede over HTTP in each mode
# (deterministic, checks itself, finishes on its own).
demo:
	$(GO) run ./cmd/demo

# Simulation tables (virtual clock, deterministic) plus a short real HTTP run.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr $(ADDR)
SERVE_URL = http://$(ADDR)/health

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for SERVE_URL to answer on
# loopback, load item-1 in lease mode (recomputed), read it again (hit),
# end its TTL, send 20 concurrent requests spread over the 4 app instances,
# print how they were answered,
# check that /metrics shows exactly one recompute for the expiry, both
# recomputing requests and the waiter gauge back at 0, print OK, then stop
# the server (the trap kills it however the recipe ends). It refuses to
# start if something already answers on that address, so it never checks
# the wrong server.
run-all:
	$(GO) run ./cmd/demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    curl -fs --max-time 5 'http://$(ADDR)/items/item-1?mode=lease' | grep -q '"source":"recomputed"' || { echo "run-all: the first read was not recomputed" >&2; exit 1; }; \
	    curl -fs --max-time 5 'http://$(ADDR)/items/item-1?mode=lease' | grep -q '"source":"hit"' || { echo "run-all: the second read was not a cache hit" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST 'http://$(ADDR)/admin/expire?key=item-1' >/dev/null || { echo "run-all: could not expire item-1" >&2; exit 1; }; \
	    curl -fs --max-time 10 --parallel --parallel-immediate --parallel-max 20 'http://$(ADDR)/items/item-1?mode=lease&instance=[0-3]&n=[1-5]' >/dev/null || { echo "run-all: a concurrent request failed" >&2; exit 1; }; \
	    m=$$(curl -fs --max-time 2 http://$(ADDR)/metrics); \
	    echo "$$m" | grep -q '^cache_recomputes_total{mode="lease",reason="expired"} 1$$' || { echo "run-all: /metrics does not show exactly one recompute for the expiry" >&2; echo "$$m" | grep '^cache_' >&2; exit 1; }; \
	    echo "$$m" | grep -q '^cache_requests_total{mode="lease",result="recomputed"} 2$$' || { echo "run-all: /metrics does not count the two recomputing requests" >&2; exit 1; }; \
	    echo "$$m" | grep -q '^cache_waiters{kind="singleflight"} 0$$' || { echo "run-all: the waiter gauge is not back at 0" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), recomputed item-1 once for 20 concurrent requests after its TTL ended, and /metrics shows the recomputes and waiters"; \
	    echo "$$m" | grep -E '^cache_(requests|waiters)_total' | sed 's/^/  /'; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
