# Consistent-hashing lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast.
GO ?= go

.PHONY: test-unit test-integration test-regression test golden run run-all load-test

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

# Start the key router on 127.0.0.1:18007 with nodes a, b and c (JSON request
# logs on stderr, GET /metrics; Ctrl-C stops it).
run:
	$(GO) run ./cmd/router -nodes a,b,c

# Simulation tables (virtual clock, deterministic) plus a short real HTTP run.
load-test:
	$(GO) run ./cmd/loadtest

# The router serves until stopped, so run-all builds it into bin/ (git-ignored),
# checks that it starts, routes a key and counts the lookup in GET /metrics.
SERVE_PREP = $(GO) build -o bin/router ./cmd/router
SERVE_CMD = bin/router -nodes a,b,c -addr 127.0.0.1:18007 -quiet
SERVE_URL = http://127.0.0.1:18007/metrics
ROUTE_URL = http://127.0.0.1:18007/route/user-42?replicas=2

# Smoke check behind run-all: start the server in the background, wait up to
# 20 s for SERVE_URL to answer 2xx on loopback, route one key, check that
# /metrics counted it, print OK, then stop it (the trap kills it however the
# recipe ends). It refuses to start if something already answers on that
# address, so it never checks the wrong server.
run-all:
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    curl -fs --max-time 5 "$(ROUTE_URL)" | grep -q '"replicas":\["b","c"\]' || { echo "run-all: GET /route/user-42 did not answer b, c" >&2; exit 1; }; \
	    curl -fs --max-time 2 "$(SERVE_URL)" | grep -q '^chash_http_requests_total{handler="route",code="200"} 1$$' || { echo "run-all: /metrics did not count the lookup" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), routed user-42 to b, c and counted it"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
