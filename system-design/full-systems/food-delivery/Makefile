# Food-delivery full-system lesson (Go). Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
# Unit tests sit next to the code (Go idiom); integration and regression tests
# live under tests/ behind build tags so `go test ./...` stays fast. The folder
# is its own Go module (go.mod), so it does not depend on its depth in the repo.
GO ?= go
ADDR = 127.0.0.1:18142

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

# Run the platform API on $(ADDR) with a clock that starts at 19:30 IST, so
# dinner restaurants are open whatever the time here (Ctrl-C drains and
# stops it). -start-at now uses the wall clock instead.
run:
	$(GO) run ./cmd/server -addr $(ADDR)

# Every worked example and failure drill in turn, with its checks, then a
# small end-to-end HTTP session (deterministic, finishes on its own).
demo:
	$(GO) run ./cmd/demo

# Simulation tables (virtual clock, deterministic) plus a short real HTTP
# run. More real runs: go run ./cmd/loadtest -http-only -repeat 10
load-test:
	$(GO) run ./cmd/loadtest

# The server runs until stopped, so run-all builds it into bin/ (git-ignored).
SERVE_PREP = $(GO) build -o bin/server ./cmd/server
SERVE_CMD = bin/server -quiet -addr $(ADDR) -start-at 19:30
SERVE_URL = http://$(ADDR)/health
ORDER = {"customer_id":"run-all","restaurant_id":"blr-r0285","items":[{"item_id":"i01","qty":1}],"drop":{"lat":12.9716,"lng":77.5946}}

# run-all: the demo (which checks itself), then a smoke check of the server:
# start it in the background, wait up to 20 s for SERVE_URL to answer on
# loopback, search Bengaluru for biryani, read a menu (a cache miss), quote
# and place an order, send the same POST again and check it is replayed,
# wait for the payment to be captured, check /metrics counts the order,
# print OK, then stop the server (the trap kills it however the recipe
# ends). It refuses to start if something already answers on that address,
# so it never checks the wrong server.
run-all:
	$(GO) run ./cmd/demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) >/dev/null & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    curl -fs --max-time 5 'http://$(ADDR)/v1/restaurants/search?city=bengaluru&lat=12.9716&lng=77.5946&q=biryani' | grep -q '"id":"blr-r0285"' || { echo "run-all: search did not find blr-r0285" >&2; exit 1; }; \
	    curl -fs --max-time 5 -D - -o /dev/null http://$(ADDR)/v1/restaurants/blr-r0285/menu | grep -qi '^X-Cache: miss' || { echo "run-all: the first menu read was not a cache miss" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST -d '$(ORDER)' http://$(ADDR)/v1/quote | grep -q '"total_paise"' || { echo "run-all: POST /v1/quote gave no total" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST -H 'Idempotency-Key: run-all-1' -d '$(ORDER)' http://$(ADDR)/v1/orders | grep -q '"id":"blr-o000001"' || { echo "run-all: POST /v1/orders did not create blr-o000001" >&2; exit 1; }; \
	    curl -fs --max-time 5 -D - -o /dev/null -X POST -H 'Idempotency-Key: run-all-1' -d '$(ORDER)' http://$(ADDR)/v1/orders | grep -qi '^Idempotent-Replay: true' || { echo "run-all: the duplicate POST was not replayed" >&2; exit 1; }; \
	    sleep 2; \
	    curl -fs --max-time 5 http://$(ADDR)/v1/orders/blr-o000001 | grep -q '"payment":"captured"' || { echo "run-all: the payment was not captured" >&2; exit 1; }; \
	    curl -fs --max-time 2 http://$(ADDR)/metrics | grep -q '^orders_placed_total{city="blr"} 1$$' || { echo "run-all: /metrics does not count the order" >&2; exit 1; }; \
	    echo "OK: the server answered $(SERVE_URL), found a restaurant, served its menu, quoted and placed an order, replayed the duplicate POST, captured the payment and counted it in /metrics"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
