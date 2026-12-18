# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test and test-contract.
# Self-contained: run every target from this folder (system-design/architectures/hexagonal).
# Author: Animesh Kumar Dubey
PYTHON ?= python3
PYTEST = $(PYTHON) -m pytest

.PHONY: test test-unit test-contract test-integration test-regression golden boundary run run-all load-test coverage

test: test-unit test-integration test-regression

# The core with in-memory adapters and fakes, the import-boundary check, the ACL, sharding, metrics, the model.
test-unit:
	$(PYTEST) -m unit tests/unit

# One contract suite per driven port, run against every adapter of that port.
test-contract:
	$(PYTEST) -m contract tests/contract

# Adapter contracts plus real HTTP, the CLI and a short real load run. CI runs this
# target (not test-contract), so the contract suites are part of it.
test-integration:
	$(PYTEST) -m "contract or integration" tests/contract tests/integration

test-regression:
	$(PYTEST) -m regression tests/regression

# Rewrites tests/regression/golden/*.json. Only run this when a behaviour
# change is intentional, then review the diff like any other code change.
golden:
	$(PYTHON) -m tests.regression.generate_golden

# The dependency rule on its own: list every import of the core, fail on a violation.
boundary:
	$(PYTHON) -m bank.boundary

# Start the bank API (HTTP adapter, outbox and payout workers, /metrics) on 127.0.0.1:18123 (Ctrl-C to stop).
# Adapters come from BANK_* variables, for example:
#   BANK_STORE=sqlite BANK_SHARDS=4 BANK_SQLITE_DIR=/tmp/bank make run
run:
	$(PYTHON) -m bank.adapters.http_api

# (a) deterministic virtual-clock simulation (also in golden/load_simulation.json),
# (b) a short real HTTP run on a free port that checks correctness only,
# (c) the same scenario timed at the three test layers (machine-dependent).
load-test:
	$(PYTHON) -m bank.loadtest

# Run the six worked examples, the import-boundary check and the partner batch file
# through the CLI adapter (they finish on their own), then a real smoke check of the
# server from `make run`: start it in the background, wait up to 20 s for /health,
# POST one transfer twice with the same Idempotency-Key and require the second answer
# to be a replay, require alice to be debited once, require /metrics to count the
# replay and to show latency per port, then stop the server (the trap stops it however
# the recipe ends). It refuses to start if something already answers on the port, so
# it never checks the wrong server.
SERVE_CMD = $(PYTHON) -m bank.adapters.http_api
BASE_URL = http://127.0.0.1:18123
SMOKE_BODY = {"from": "alice", "to": "bob", "amount": 2500, "currency": "USD"}
POST_SMOKE = curl -fs --max-time 5 -X POST "$(BASE_URL)/transfers" -H "Idempotency-Key: smoke-1" \
	-H "Content-Type: application/json" -H "X-Request-ID: smoke-check" -d '$(SMOKE_BODY)'

run-all:
	$(PYTHON) -m bank.demo
	@echo
	$(PYTHON) -m bank.boundary
	@echo
	$(PYTHON) -m bank.adapters.cli examples/batch.csv
	@echo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(BASE_URL)/health"; then \
	  echo "run-all: something already answers on $(BASE_URL); stop it first" >&2; exit 1; \
	fi; \
	BANK_STORE=memory $(SERVE_CMD) >/dev/null 2>&1 & pid=$$!; \
	i=0; until curl -fs -o /dev/null --max-time 2 "$(BASE_URL)/health"; do \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(BASE_URL)/health" >&2; exit 1; }; \
	  i=$$((i+1)); [ $$i -lt 40 ] || { echo "run-all: no answer from $(BASE_URL)/health within 20 s" >&2; exit 1; }; \
	  sleep 0.5; \
	done; \
	$(POST_SMOKE) -o /dev/null || { echo "run-all: the first POST /transfers failed" >&2; exit 1; }; \
	$(POST_SMOKE) -o /dev/null -D - | grep -qi '^Idempotent-Replayed: true' \
	  || { echo "run-all: the retry with the same key was not a replay" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/accounts/alice" | grep -q '"balance":97500' \
	  || { echo "run-all: alice was not debited exactly once" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/metrics" | grep -q '^bank_idempotent_replays_total 1$$' \
	  || { echo "run-all: /metrics does not count the replay" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/metrics" | grep -q '^port_call_duration_seconds_count{port="repository",adapter="memory"}' \
	  || { echo "run-all: /metrics has no latency for the repository port" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) made one transfer, replayed the retry (Idempotent-Replayed: true), debited alice once, and /metrics shows the replay and per-port latency"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=bank --cov-report=term --cov-report=xml:coverage.xml
