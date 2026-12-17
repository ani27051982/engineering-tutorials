# Circuit-breaker lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod), so it does not depend on its depth in the repo.
GO ?= go
ADDR = 127.0.0.1:18103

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

# Run the product API with circuit breakers on $(ADDR), with the fake
# downstream in-process (Ctrl-C drains and stops it). Break the downstream with
#   curl -X POST 'http://$(ADDR)/admin/downstream?route=price&mode=fail'
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example in turn, then the HTTP service against its fake
# downstream (deterministic, checks itself, finishes on its own).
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
# loopback, get a price (from the dependency), switch the fake downstream's
# price route to fail, send 25 requests, check that /metrics shows the price
# breaker open and that the cached price is still served, print OK, then stop
# the server (the trap kills it however the recipe ends). It refuses to start
# if something already answers on that address, so it never checks the wrong
# server.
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
	    curl -fs --max-time 5 http://$(ADDR)/price/sku-1 | grep -q '"source":"primary"' || { echo "run-all: GET /price/sku-1 did not answer from the dependency" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST "http://$(ADDR)/admin/downstream?route=price&mode=fail" >/dev/null || { echo "run-all: could not break the downstream" >&2; exit 1; }; \
	    n=0; while [ $$n -lt 25 ]; do curl -s -o /dev/null --max-time 5 http://$(ADDR)/price/sku-1; n=$$((n+1)); done; \
	    curl -fs --max-time 2 http://$(ADDR)/metrics | grep -q '^circuit_breaker_state{breaker=".* GET /price/{sku}",state="open"} 1$$' || { echo "run-all: /metrics does not show the price breaker open" >&2; exit 1; }; \
	    curl -fs --max-time 5 http://$(ADDR)/price/sku-1 | grep -q '"source":"cache"' || { echo "run-all: the open breaker did not fall back to the cache" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), opened the price breaker after the downstream failed, showed it in /metrics and served the cached price"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
