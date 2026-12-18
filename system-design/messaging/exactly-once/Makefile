# Author: Animesh Kumar Dubey
#
# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md).
#
#   make test-unit          unit tests inside each module (#[cfg(test)] mod tests)
#   make test-integration   tests/integration/main.rs (real HTTP on 127.0.0.1:0,
#                           the fault schedule on the virtual clock)
#   make test-regression    tests/regression/main.rs (golden JSON + named bugs)
#   make test               all three
#   make golden             regenerate tests/regression/golden/*.json
#   make load-test          nine delivery strategies under one fault schedule
#                           (lost acks, a zombie producer, a broker failover,
#                           consumer crashes, a rebalance) on a virtual clock,
#                           the window, transaction and partition sweeps, then
#                           a short real HTTP run on 127.0.0.1:0
#   make run                start the ledger service on 127.0.0.1:18128
#   make run-all            print every worked example, then start the service,
#                           check /health, send one payment twice, check the
#                           balance and /metrics, and stop it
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
	$(CARGO) run --bin ledger-service -- --addr 127.0.0.1:18128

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
SERVE_PREP = $(CARGO) build --quiet --bin ledger-service
SERVE_CMD = "$${CARGO_TARGET_DIR:-target}/debug/ledger-service" --addr 127.0.0.1:18128
SERVE_BASE = http://127.0.0.1:18128
SERVE_URL = $(SERVE_BASE)/health
SMOKE_BODY = {"payment_id":"smoke-1","account":"acct-smoke","amount_cents":250}

# run-all: first every scenario, then a smoke check: start the service in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, send
# one payment (201), send it again (200, replayed), check the balance is 250
# (not 500) and that /metrics counts one applied payment and one caught
# duplicate, print OK and stop it (the trap kills it however the recipe
# ends). It refuses to start if something already answers on that address,
# so it never checks the wrong server.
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
	    code=$$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 -X POST -H 'Idempotency-Key: smoke-1' -d '$(SMOKE_BODY)' "$(SERVE_BASE)/payments"); \
	    [ "$$code" = 201 ] || { echo "run-all: first POST /payments answered $$code, not 201" >&2; exit 1; }; \
	    curl -fs --max-time 5 -X POST -H 'Idempotency-Key: smoke-1' -d '$(SMOKE_BODY)' "$(SERVE_BASE)/payments" | grep -q '"status":"replayed"' \
	      || { echo "run-all: the repeated payment was not replayed" >&2; exit 1; }; \
	    curl -fs --max-time 5 "$(SERVE_BASE)/accounts/acct-smoke" | grep -q '"balance_cents":250}' \
	      || { echo "run-all: the balance is not 250" >&2; exit 1; }; \
	    metrics=$$(curl -fs --max-time 5 "$(SERVE_BASE)/metrics"); \
	    echo "$$metrics" | grep -q '^eos_ledger_applied_total 1$$' \
	      || { echo "run-all: /metrics does not count one applied payment" >&2; exit 1; }; \
	    echo "$$metrics" | grep -q '^eos_duplicates_caught_total{layer="api_key"} 1$$' \
	      || { echo "run-all: /metrics does not count the caught duplicate" >&2; exit 1; }; \
	    echo "OK: the ledger service answered $(SERVE_URL), applied one payment once and counted it in /metrics"; exit 0; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the service exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
