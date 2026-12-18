# Sticky-sessions lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod), so it does not depend on its depth in the repo.
GO ?= go
ADDR = 127.0.0.1:18133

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

# Run the sticky proxy on $(ADDR) in front of 4 in-process backends (Ctrl-C
# stops it). Try another method with
#   go run ./cmd/server -addr $(ADDR) -method consistent-hash
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example in turn, then the real proxy and backends on loopback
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
# loopback, add 3 items to a cart (the recipe keeps the sid and lb cookies
# like a browser would) and check that all three landed on the same backend,
# kill that backend, check that the next read is answered by another backend
# with the cart intact (version 3, failover to the synchronous replica), check
# /metrics for the retry and the request counter, print OK, then stop the
# server (the trap kills it however the recipe ends). It refuses to start if
# something already answers on that address, so it never checks the wrong
# server.
run-all:
	$(GO) run ./cmd/demo
	@pid=; sid=; lb=; body=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	req() { \
	  out=$$(curl -fs -i --max-time 5 -H "Cookie: sid=$$sid; lb=$$lb" "$$@" | tr -d '\r') || return 1; \
	  v=$$(echo "$$out" | sed -n 's/^Set-Cookie: sid=\([^;]*\);.*/\1/p'); [ -z "$$v" ] || sid=$$v; \
	  v=$$(echo "$$out" | sed -n 's/^Set-Cookie: lb=\([^;]*\);.*/\1/p'); [ -z "$$v" ] || lb=$$v; \
	  body=$$(echo "$$out" | tail -n 1); \
	}; \
	backend() { echo "$$body" | sed -n 's/.*"backend":"\([a-z0-9]*\)".*/\1/p'; }; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    req -X POST "http://$(ADDR)/session/items?item=book" || { echo "run-all: POST /session/items failed" >&2; exit 1; }; home=$$(backend); \
	    for item in pen lamp; do \
	      req -X POST "http://$(ADDR)/session/items?item=$$item" || { echo "run-all: POST /session/items failed" >&2; exit 1; }; \
	      [ -n "$$home" ] && [ "$$(backend)" = "$$home" ] || { echo "run-all: the cart was not sticky: $$body" >&2; exit 1; }; \
	    done; \
	    curl -fs --max-time 5 -X POST "http://$(ADDR)/admin/kill?node=$$home" >/dev/null || { echo "run-all: could not kill $$home" >&2; exit 1; }; \
	    req "http://$(ADDR)/session" || { echo "run-all: GET /session failed after the crash" >&2; exit 1; }; \
	    echo "$$body" | grep -q '"version":3' || { echo "run-all: the cart did not survive the crash of $$home: $$body" >&2; exit 1; }; \
	    [ "$$(backend)" != "$$home" ] || { echo "run-all: still served by the killed backend $$home" >&2; exit 1; }; \
	    metrics=$$(curl -fs --max-time 2 http://$(ADDR)/metrics); \
	    echo "$$metrics" | grep -q '^sticky_retries_total{outcome="retried"} 1$$' || { echo "run-all: /metrics does not show the retry after the refused connection" >&2; exit 1; }; \
	    echo "$$metrics" | grep -q "^sticky_requests_total{backend=\"$$home\",code=\"200\"} 3$$" || { echo "run-all: /metrics does not count 3 requests on $$home" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), kept a cart on $$home for 3 writes, failed over to $$(backend) with the cart intact when $$home was killed, and /metrics shows the retry"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
