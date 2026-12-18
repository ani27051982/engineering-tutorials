# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/scalability/latency-percentiles-capacity-planning).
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

# Start the latency service (POST /samples, GET /percentiles, /slo, /plan,
# /queueing, /metrics, ...) on 127.0.0.1:18137 (Ctrl-C to stop).
run:
	$(PYTHON) -m latency.http_api

# (a) deterministic virtual-clock load test with a 2 s stall (also in
# golden/load_simulation.json), (b) a short real HTTP run on a free port that
# checks correctness only (counts, duplicates, percentiles within the error bound).
load-test:
	$(PYTHON) -m latency.loadtest

# Run the six worked examples (they finish on their own), then a real smoke
# check of the server from `make run`: start it in the background, wait up to
# 20 s for /health, post 100 samples (1 to 100 ms) as batch "smoke-1", post the
# same batch again and require "duplicate", require /percentiles to count 100
# samples, require /plan to answer with an instance count and /metrics to
# count 100 accepted samples and 1 duplicate batch, then stop the server (the
# trap kills it however the recipe ends). It refuses to start if something
# already answers on the port, so it never checks the wrong server.
SERVE_CMD = $(PYTHON) -m latency.http_api
BASE_URL = http://127.0.0.1:18137
SMOKE_BODY = {"series":"smoke","host":"run-all","batch_id":"smoke-1","latencies_ms":[$(shell seq -s, 1 100)]}

run-all:
	$(PYTHON) -m latency.demo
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
	curl -fs --max-time 5 -X POST -H 'Content-Type: application/json' -d '$(SMOKE_BODY)' "$(BASE_URL)/samples" | grep -q '"accepted":100' \
	  || { echo "run-all: POST /samples did not accept 100 samples" >&2; exit 1; }; \
	curl -fs --max-time 5 -X POST -H 'Content-Type: application/json' -d '$(SMOKE_BODY)' "$(BASE_URL)/samples" | grep -q '"status":"duplicate"' \
	  || { echo "run-all: the retried batch was not answered as a duplicate" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/percentiles?series=smoke&q=50,99" | grep -q '"count":100' \
	  || { echo "run-all: GET /percentiles did not count 100 samples" >&2; exit 1; }; \
	curl -fs --max-time 5 -X POST -H 'Content-Type: application/json' -d '{"current_peak_qps":20000}' "$(BASE_URL)/plan" | grep -q '"instances_total":' \
	  || { echo "run-all: POST /plan failed" >&2; exit 1; }; \
	metrics=$$(curl -fs --max-time 5 "$(BASE_URL)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^latency_samples_total{result="accepted"} 100$$' \
	  || { echo "run-all: /metrics does not count 100 accepted samples" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^latency_batches_total{result="duplicate"} 1$$' \
	  || { echo "run-all: /metrics does not count the duplicate batch" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^ingested_latency_seconds_count{series="smoke"} 100$$' \
	  || { echo "run-all: /metrics has no histogram for the smoke series" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) accepted 100 samples, answered the retry as a duplicate, counted 100 in /percentiles, answered /plan and counted both on /metrics"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=latency --cov-report=term --cov-report=xml:coverage.xml
