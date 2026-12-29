# Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../CONTRIBUTING.md).
#
#   make test-unit          unit tests inside each module (#[cfg(test)] mod tests)
#   make test-integration   tests/integration/main.rs (real HTTP on 127.0.0.1)
#   make test-regression    tests/regression/main.rs (golden JSON + named bugs)
#   make test               all three
#   make golden             regenerate tests/regression/golden/*.json
#   make load-test          fleet simulation on a virtual clock (1, 4, 16 nodes)
#                           + a short real HTTP run on 127.0.0.1:0
#
# Extras: make run (start the ID service on 127.0.0.1:18004), make run-all
# (build it, check that it answers, stop it), make lint
# (clippy with warnings as errors), make fmt, make doc, make clean.

CARGO ?= cargo

.PHONY: test test-unit test-integration test-regression test-cmd golden load-test run lint fmt doc clean run-all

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

# The ticket counters live in ticket-data/. Keep it: `make clean` does too.
run:
	$(CARGO) run --bin idserver -- --addr 127.0.0.1:18004 --tickets ticket-data

lint:
	$(CARGO) clippy --all-targets -- -D warnings

fmt:
	$(CARGO) fmt

doc:
	$(CARGO) doc --no-deps

clean:
	$(CARGO) clean

# idserver serves until stopped, so run-all builds it and checks that it starts and answers.
SERVE_PREP = $(CARGO) build --quiet --bin idserver
SERVE_CMD = "$${CARGO_TARGET_DIR:-target}/debug/idserver" --addr 127.0.0.1:18004 --tickets ticket-data
SERVE_URL = http://127.0.0.1:18004/healthz

# Smoke check behind run-all: start the server in the background, wait up to
# 20 s for SERVE_URL to answer 2xx on loopback, print OK, then stop it (the
# trap kills it however the recipe ends). It refuses to start if something
# already answers on that address, so it never checks the wrong server.
run-all:
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then echo "OK: the server answered $(SERVE_URL)"; exit 0; fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
