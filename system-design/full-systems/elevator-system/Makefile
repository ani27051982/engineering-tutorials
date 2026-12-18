# Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
#
#   make test-unit          unit tests inside each module (#[cfg(test)] mod tests)
#   make test-integration   tests/integration/main.rs (real HTTP on 127.0.0.1:0,
#                           the service's clock stopped and advanced by the test)
#   make test-regression    tests/regression/main.rs (golden JSON + named bugs)
#   make test               all three
#   make golden             regenerate tests/regression/golden/*.json
#   make load-test          a whole working day on a virtual clock for every
#                           dispatcher (deterministic), then a short real HTTP
#                           run on 127.0.0.1:0 with a controller crash and a car
#                           breakdown, checking every request arrives exactly once
#   make run                start the group controller on 127.0.0.1:18141
#   make run-all            print every worked example, then start the service,
#                           check /health, one destination request until the
#                           passenger arrives, /v1/status and /metrics, and stop it
#
# Extras: make scenarios (print the worked examples), make lint (clippy with
# warnings as errors), make fmt, make doc, make clean.

CARGO ?= cargo

.PHONY: test test-unit test-integration test-regression test-cmd golden load-test run lint fmt doc clean run-all scenarios

test: test-unit test-integration test-regression

test-unit:
	$(CARGO) test --lib

test-integration:
	$(CARGO) test --test integration

test-regression:
	$(CARGO) test --test regression

# The server binary and the examples, run as programs (tests/cmd/main.rs).
test-cmd:
	$(CARGO) test --test cmd

# Regenerate tests/regression/golden/*.json (only when a change is intended).
golden:
	$(CARGO) run --quiet --example golden

# The deterministic day (its numbers are in tests/regression/golden/
# loadtest.json) and a real HTTP run whose timings depend on the machine.
load-test:
	$(CARGO) run --quiet --example loadtest

run:
	$(CARGO) run --bin elevator-service -- --addr 127.0.0.1:18141

lint:
	$(CARGO) clippy --all-targets -- -D warnings

fmt:
	$(CARGO) fmt

doc:
	$(CARGO) doc --no-deps

clean:
	$(CARGO) clean

# Every worked example (the same JSON as the golden files).
scenarios:
	$(CARGO) run --quiet --example scenarios

# The service serves until stopped, so run-all builds it and checks that it
# starts and answers.
SERVE_PREP = $(CARGO) build --quiet --bin elevator-service
SERVE_CMD = "$${CARGO_TARGET_DIR:-target}/debug/elevator-service" --addr 127.0.0.1:18141 --speed 20
SERVE_BASE = http://127.0.0.1:18141
SERVE_URL = $(SERVE_BASE)/health

# run-all: first every scenario, then a smoke check: start the service in
# the background (virtual clock at 20x), wait up to 20 s for SERVE_URL to
# answer 2xx on loopback, ask for a trip from the lobby to floor 25, poll it
# until the passenger has arrived (at most 30 s), check that /v1/status shows
# no invariant violation and that /metrics counts the request and the
# delivery, print OK and stop it (the trap kills it however the recipe ends).
# It refuses to start if something already answers on that address, so it
# never checks the wrong server.
run-all: scenarios
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) 2>/dev/null & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    curl -fs --max-time 5 -X POST -H 'Idempotency-Key: run-all-1' --data '{"from":0,"to":25}' \
	      "$(SERVE_BASE)/v1/destination-requests" | grep -q '"id":"dr-000001"' \
	      || { echo "run-all: POST /v1/destination-requests did not answer 202 with an id" >&2; exit 1; }; \
	    j=0; until curl -fs --max-time 5 "$(SERVE_BASE)/v1/destination-requests/dr-000001" | grep -q '"status":"delivered"'; do \
	      j=$$((j+1)); [ $$j -lt 60 ] || { echo "run-all: dr-000001 not delivered within 30 s" >&2; exit 1; }; \
	      kill -0 $$pid 2>/dev/null || { echo "run-all: the service exited" >&2; exit 1; }; \
	      sleep 0.5; \
	    done; \
	    curl -fs --max-time 5 "$(SERVE_BASE)/v1/status" | grep -q '"invariant_violations":0' \
	      || { echo "run-all: /v1/status reports invariant violations" >&2; exit 1; }; \
	    metrics=$$(curl -fs --max-time 5 "$(SERVE_BASE)/metrics"); \
	    echo "$$metrics" | grep -q '^elevator_destination_requests_total{result="new"} 1$$' \
	      || { echo "run-all: /metrics does not count the request" >&2; exit 1; }; \
	    echo "$$metrics" | grep -q '^elevator_passengers_delivered_total 1$$' \
	      || { echo "run-all: /metrics does not count the delivery" >&2; exit 1; }; \
	    echo "OK: the service answered $(SERVE_URL), carried dr-000001 from floor 0 to 25, /v1/status and /metrics"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the service exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
