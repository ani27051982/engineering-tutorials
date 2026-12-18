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
#   make load-test          1,000 sidecars on a virtual clock (config rollout,
#                           full vs incremental push; one bad endpoint with and
#                           without retries and outlier detection; a retry
#                           storm; latency and memory per hop), then a short
#                           real HTTP run through the demo mesh on 127.0.0.1:0
#   make run                start the demo mesh; the orders sidecar listens on
#                           127.0.0.1:18109 (every other port is OS-chosen)
#   make run-all            print every worked example, then start the mesh,
#                           check /ready, an outbound call, that a call with
#                           no identity is refused, and /metrics, and stop it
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
	$(CARGO) run --bin mesh -- --addr 127.0.0.1:18109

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

# The mesh serves until stopped, so run-all builds it and checks that it
# starts and answers.
SERVE_PREP = $(CARGO) build --quiet --bin mesh
SERVE_CMD = "$${CARGO_TARGET_DIR:-target}/debug/mesh" --addr 127.0.0.1:18109
SERVE_BASE = http://127.0.0.1:18109
SERVE_URL = $(SERVE_BASE)/ready

# run-all: first every scenario, then a smoke check: start the mesh in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, check
# that an outbound call reaches an inventory replica, that /orders/1 without
# an identity header is refused with 401, and that /metrics has the config
# version gauge, print OK and stop it (the trap kills it however the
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
	    curl -fs --max-time 5 "$(SERVE_BASE)/outbound/inventory/items/1" | grep -q '"item":1' \
	      || { echo "run-all: GET /outbound/inventory/items/1 did not answer 200" >&2; exit 1; }; \
	    code=$$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$(SERVE_BASE)/orders/1"); \
	    [ "$$code" = 401 ] || { echo "run-all: /orders/1 without identity answered $$code, not 401" >&2; exit 1; }; \
	    curl -fs --max-time 5 "$(SERVE_BASE)/metrics" | grep -q '^sidecar_config_version [1-9]' \
	      || { echo "run-all: /metrics has no config version" >&2; exit 1; }; \
	    echo "OK: the mesh answered $(SERVE_URL), /outbound/inventory/items/1, 401 on /orders/1 and /metrics"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the mesh exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
