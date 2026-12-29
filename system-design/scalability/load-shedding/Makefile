# Load-shedding lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod), so it does not depend on its depth in the repo.
GO ?= go
ADDR = 127.0.0.1:18138

.PHONY: test-unit test-integration test-regression test golden run demo run-all load-test

test-unit:
	$(GO) vet -tags "integration regression" ./...
	$(GO) test -count=1 -timeout 120s ./...

test-integration:
	$(GO) test -count=1 -timeout 120s -tags integration ./tests/integration/

test-regression:
	$(GO) test -count=1 -timeout 120s -tags regression ./tests/regression/

test: test-unit test-integration test-regression

# Regenerate tests/regression/golden/*.json (only when a change is intended).
golden:
	$(GO) run ./cmd/golden

# Run the shop API with the full shedding strategy on $(ADDR) (Ctrl-C drains
# and stops it). Try -strategy none to see goodput fall under overload:
#   go run ./cmd/server -strategy none
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example in turn, then the HTTP service with its workers held
# busy on purpose (deterministic, checks itself, finishes on its own).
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
# loopback, browse an item, place a checkout, send a search whose deadline
# cannot be met and check that it is shed with reason deadline, check that
# /metrics counts it and that /ready answers 200, print OK, then stop the
# server (the trap kills it however the recipe ends). It refuses to start if
# something already answers on that address, so it never checks the wrong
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
	    curl -fs --max-time 5 -D - http://$(ADDR)/browse/sku-1 | grep -qi '^X-Class: normal' || { echo "run-all: GET /browse/sku-1 did not answer 200 as class normal" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST -H 'Idempotency-Key: run-all-1' -d '{"item":"sku-1","qty":1}' http://$(ADDR)/checkout | grep -q '"order_id"' || { echo "run-all: POST /checkout did not create an order" >&2; exit 1; }; \
	    curl -s --max-time 5 -o /dev/null -D - -H 'X-Deadline-Ms: 1' 'http://$(ADDR)/search?q=lamp' | grep -qi '^X-Shed-Reason: deadline' || { echo "run-all: a search with a 1 ms deadline was not shed" >&2; exit 1; }; \
	    curl -fs --max-time 2 http://$(ADDR)/metrics | grep -q '^requests_shed_total{class="normal",reason="deadline"} 1$$' || { echo "run-all: /metrics does not count the shed search" >&2; exit 1; }; \
	    curl -fs --max-time 2 -o /dev/null http://$(ADDR)/ready || { echo "run-all: /ready is not 200" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), served a browse and a checkout, shed a search that could not meet its deadline, counted it in /metrics and is ready"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
