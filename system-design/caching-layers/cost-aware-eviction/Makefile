# Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
#
#   make test-unit          unit tests inside each module (#[cfg(test)] mod tests)
#   make test-integration   tests/integration/main.rs (real HTTP on 127.0.0.1:0,
#                           the failure test on the virtual clock)
#   make test-regression    tests/regression/main.rs (golden JSON, README tables,
#                           named bugs)
#   make test               all three
#   make golden             regenerate tests/regression/golden/*.json
#   make load-test          every policy on every workload, the failure test,
#                           then a short real HTTP run on 127.0.0.1:0
#   make run                start the cache service on 127.0.0.1:18154
#   make run-all            print every worked example, then start the service,
#                           check /health, one item and /metrics, and stop it
#
# Extras: make scenarios (print the worked examples), make test-cmd (run the
# programs under cmd/), make lint (clippy with warnings as errors), make fmt,
# make doc, make clean.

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

# The deterministic simulations (their numbers are in the golden files) and a
# real HTTP run whose time depends on the machine.
load-test:
	$(CARGO) run --quiet --example loadtest

run:
	$(CARGO) run --bin eviction-service -- --addr 127.0.0.1:18154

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
SERVE_PREP = $(CARGO) build --quiet --bin eviction-service
SERVE_CMD = "$${CARGO_TARGET_DIR:-target}/debug/eviction-service" --addr 127.0.0.1:18154
SERVE_BASE = http://127.0.0.1:18154
SERVE_URL = $(SERVE_BASE)/health

# run-all: first every scenario, then a smoke check: start the service in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, read
# item 42 twice (the second read must come from memory), check that /metrics
# counts one database read and one memory read, print OK and stop it (the trap
# stops it however the recipe ends). It refuses to start if something already
# answers on that address, so it never checks the wrong server.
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
	    curl -fs -D - -o /dev/null --max-time 5 "$(SERVE_BASE)/items/42" | grep -q '^x-cache-source: db' \
	      || { echo "run-all: first GET /items/42 did not come from the database" >&2; exit 1; }; \
	    curl -fs -D - -o /dev/null --max-time 5 "$(SERVE_BASE)/items/42" | grep -q '^x-cache-source: memory' \
	      || { echo "run-all: second GET /items/42 did not come from memory" >&2; exit 1; }; \
	    m=$$(curl -fs --max-time 5 "$(SERVE_BASE)/metrics"); \
	    echo "$$m" | grep -q '^cae_reads_total{source="db"} 1$$' \
	      && echo "$$m" | grep -q '^cae_reads_total{source="memory"} 1$$' \
	      || { echo "run-all: /metrics does not count one database read and one memory read" >&2; exit 1; }; \
	    echo "OK: the service answered $(SERVE_URL), /items/42 (db, then memory) and /metrics"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the service exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
