# Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
#
#   make test-unit          unit tests inside each module (#[cfg(test)] mod tests)
#   make test-integration   tests/integration/main.rs (real HTTP on 127.0.0.1:0,
#                           partitions, crashes and rebalancing on the virtual clock)
#   make test-regression    tests/regression/main.rs (golden JSON + named bugs)
#   make test               all three
#   make golden             regenerate tests/regression/golden/*.json
#   make load-test          5 replicas in 2 regions through a 10 s partition at
#                           every consistency level (virtual clock), then a short
#                           real HTTP run on 127.0.0.1:0
#   make run                start the key-value service on 127.0.0.1:18118
#   make run-all            print every worked example, then start the service,
#                           check /health, an ALL write, a ONE read from the other
#                           region and /metrics, and stop it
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

# The deterministic simulation (its numbers are in tests/regression/golden/
# loadtest.json) and a real HTTP run whose timings depend on the machine.
load-test:
	$(CARGO) run --quiet --example loadtest

run:
	$(CARGO) run --bin kv-service -- --addr 127.0.0.1:18118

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
SERVE_PREP = $(CARGO) build --quiet --bin kv-service
SERVE_CMD = "$${CARGO_TARGET_DIR:-target}/debug/kv-service" --addr 127.0.0.1:18118
SERVE_BASE = http://127.0.0.1:18118
SERVE_URL = $(SERVE_BASE)/health

# run-all: first every scenario, then a smoke check: start the service in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, write
# a key at ALL, read it back at ONE from eu-west (W + R = 5 + 1 > 5, so the
# read must see it), and check that /metrics counts exactly that one ALL write
# and one ONE read, print OK and stop it
# (the trap kills it however the recipe ends). It refuses to start if
# something already answers on that address, so it never checks the wrong
# server.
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
	    curl -fs --max-time 5 -X PUT --data 'hello' "$(SERVE_BASE)/kv/smoke?cl=all" | grep -q '"outcome":"ok"' \
	      || { echo "run-all: PUT /kv/smoke?cl=all did not answer 200" >&2; exit 1; }; \
	    curl -fs --max-time 5 "$(SERVE_BASE)/kv/smoke?cl=one&region=eu-west" | grep -q '"value":"hello"' \
	      || { echo "run-all: GET /kv/smoke?cl=one&region=eu-west did not return the value" >&2; exit 1; }; \
	    m=$$(curl -fs --max-time 5 "$(SERVE_BASE)/metrics"); \
	    echo "$$m" | grep -q '^kv_requests_total{op="put",cl="all",outcome="ok"} 1$$' \
	      && echo "$$m" | grep -q '^kv_requests_total{op="get",cl="one",outcome="ok"} 1$$' \
	      || { echo "run-all: /metrics does not count one ALL write and one ONE read" >&2; exit 1; }; \
	    echo "OK: the service answered $(SERVE_URL), PUT /kv/smoke (all), GET /kv/smoke (one, eu-west) and /metrics"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the service exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
