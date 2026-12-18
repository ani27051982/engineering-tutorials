# Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
#
#   make test-unit          unit tests inside each module (#[cfg(test)] mod tests)
#   make test-integration   tests/integration/main.rs (real HTTP on 127.0.0.1:0,
#                           failure injection on the virtual clock)
#   make test-regression    tests/regression/main.rs (golden JSON + named bugs)
#   make test               all three
#   make golden             regenerate tests/regression/golden/*.json
#   make load-test          50 app instances on a virtual clock (L2 only, L1 LRU,
#                           L1 W-TinyLFU, TTL only), the L2 node failure runs,
#                           then a short real HTTP run on 127.0.0.1:0
#   make run                start the cache service on 127.0.0.1:18113
#   make run-all            print every worked example, then start the service,
#                           check /health, one read and /metrics, and stop it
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
	$(CARGO) run --bin cache-service -- --addr 127.0.0.1:18113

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
SERVE_PREP = $(CARGO) build --quiet --bin cache-service
SERVE_CMD = "$${CARGO_TARGET_DIR:-target}/debug/cache-service" --addr 127.0.0.1:18113
SERVE_BASE = http://127.0.0.1:18113
SERVE_URL = $(SERVE_BASE)/health

# run-all: first every scenario, then a smoke check: start the service in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, read
# item 42 twice (the second read must come from L1) and check that /metrics
# counts one database read and one L1 read, print OK and stop it (the trap kills it however the
# recipe ends). It refuses to start if something already answers on that
# address, so it never checks the wrong server.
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
	    curl -fs --max-time 5 "$(SERVE_BASE)/items/42" | grep -q '"source":"db"' \
	      || { echo "run-all: first GET /items/42 did not answer 200 from the database" >&2; exit 1; }; \
	    curl -fs --max-time 5 "$(SERVE_BASE)/items/42" | grep -q '"source":"l1"' \
	      || { echo "run-all: second GET /items/42 did not come from L1" >&2; exit 1; }; \
	    m=$$(curl -fs --max-time 5 "$(SERVE_BASE)/metrics"); \
	    echo "$$m" | grep -q '^mlc_reads_total{source="db"} 1$$' \
	      && echo "$$m" | grep -q '^mlc_reads_total{source="l1"} 1$$' \
	      || { echo "run-all: /metrics does not count one database read and one L1 read" >&2; exit 1; }; \
	    echo "OK: the service answered $(SERVE_URL), /items/42 (db, then l1) and /metrics"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the service exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
