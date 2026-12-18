# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/patterns/idempotency-keys).
# Author: Animesh Kumar Dubey
PYTHON ?= python3
PYTEST = $(PYTHON) -m pytest

.PHONY: test test-unit test-integration test-regression golden run run-all load-test coverage

test: test-unit test-integration test-regression

test-unit:
	$(PYTEST) -m unit tests/unit

test-integration:
	$(PYTEST) -m integration tests/integration

test-regression:
	$(PYTEST) -m regression tests/regression

# Rewrites tests/regression/golden/*.json. Only run this when a behaviour
# change is intentional, then review the diff like any other code change.
golden:
	$(PYTHON) -m tests.regression.generate_golden

# Start the transfer API (idempotency keys, recovery worker, /metrics) on 127.0.0.1:18106 (Ctrl-C to stop).
run:
	$(PYTHON) -m idempotency.http_api

# (a) deterministic virtual-clock simulation (also in golden/load_simulation.json),
# (b) a short real HTTP run on a free port that checks correctness only.
load-test:
	$(PYTHON) -m idempotency.loadtest

# Run the five worked examples (they finish on their own), then a real smoke
# check of the server from `make run`: start it in the background, wait up to
# 20 s for /health, POST one transfer twice with the same Idempotency-Key and
# require the second answer to be a replay, require /metrics to count it,
# then stop the server (the trap kills it however the recipe ends). It
# refuses to start if something already answers on the port, so it never
# checks the wrong server.
SERVE_CMD = $(PYTHON) -m idempotency.http_api
BASE_URL = http://127.0.0.1:18106
SMOKE_BODY = {"from_account": "acc-1", "to": "ext-smoke", "amount": 100, "currency": "USD"}
POST_SMOKE = curl -fs --max-time 5 -X POST "$(BASE_URL)/transfers" -H "X-Client-Id: acme" \
	-H "Idempotency-Key: smoke-1" -H "Content-Type: application/json" -d '$(SMOKE_BODY)'

run-all:
	$(PYTHON) -m idempotency.demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(BASE_URL)/health"; then \
	  echo "run-all: something already answers on $(BASE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_CMD) >/dev/null 2>&1 & pid=$$!; \
	i=0; until curl -fs -o /dev/null --max-time 2 "$(BASE_URL)/health"; do \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(BASE_URL)/health" >&2; exit 1; }; \
	  i=$$((i+1)); [ $$i -lt 40 ] || { echo "run-all: no answer from $(BASE_URL)/health within 20 s" >&2; exit 1; }; \
	  sleep 0.5; \
	done; \
	$(POST_SMOKE) -o /dev/null || { echo "run-all: the first POST /transfers failed" >&2; exit 1; }; \
	$(POST_SMOKE) -o /dev/null -D - | grep -qi '^Idempotent-Replayed: true' \
	  || { echo "run-all: the retry with the same key was not a replay" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/metrics" | grep -q '^idempotency_replays_total 1$$' \
	  || { echo "run-all: /metrics does not count the replay" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) made one transfer, replayed the retry (Idempotent-Replayed: true) and counted it on /metrics"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=idempotency --cov-report=term --cov-report=xml:coverage.xml
