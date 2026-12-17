# Load-balancing lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast.
GO ?= go

.PHONY: test-unit test-integration test-regression test golden vet run serve run-all load-test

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

# Run the demo: every example in turn, one line per step (finishes on its own).
run:
	$(GO) run ./cmd/demo

# Run the load balancer as a server on 127.0.0.1:18001 with four demo
# backends, GET /metrics and JSON request logs (Ctrl-C drains and stops it).
serve:
	$(GO) run ./cmd/server

# Simulation table (virtual clock, deterministic) plus a short real HTTP run.
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored)
# and checks that it starts, forwards a request and answers GET /metrics.
SERVE_PREP = $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr 127.0.0.1:18001
SERVE_URL = http://127.0.0.1:18001/metrics

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for SERVE_URL to answer 2xx on
# loopback, send one request through the proxy, check that /metrics counted
# it, print OK, then stop it (the trap kills it however the recipe ends). It
# refuses to start if something already answers on that address, so it never
# checks the wrong server.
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
	    curl -fs -o /dev/null --max-time 5 http://127.0.0.1:18001/hello || { echo "run-all: the proxy did not forward GET /hello" >&2; exit 1; }; \
	    curl -fs --max-time 2 "$(SERVE_URL)" | grep -q '^lb_responses_total{code="200"} 1$$' || { echo "run-all: /metrics did not count the request" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), forwarded GET /hello and counted it"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
