# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/databases/time-series-and-search).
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

# Start both stores behind one API (4 TSDB shards by series hash, 4 search
# shards with 1 replica, refresh every second) on 127.0.0.1:18120 (Ctrl-C to stop).
run:
	$(PYTHON) -m stores.http_api

# (a) deterministic virtual-clock simulation (also in golden/load_simulation.json),
# (b) a short real HTTP run on a free port that checks correctness only.
load-test:
	$(PYTHON) -m stores.loadtest

# Run the six worked examples (they finish on their own), then a real smoke
# check of the server from `make run`: start it in the background, wait up to
# 20 s for /health, write three samples of smoke_metric, read the newest back
# with GET /query, index a document with refresh=wait_for, find it with
# GET /search, require /metrics to count the three samples and the document,
# then stop the server (the trap kills it however the recipe ends). It refuses
# to start if something already answers on the port, so it never checks the
# wrong server.
SERVE_CMD = $(PYTHON) -m stores.http_api
BASE_URL = http://127.0.0.1:18120

run-all:
	$(PYTHON) -m stores.demo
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
	now=$$($(PYTHON) -c 'import time; print(int(time.time() * 1000))'); \
	curl -fs --max-time 5 -X POST -H 'Content-Type: application/json' \
	  -d "{\"series\":[{\"labels\":{\"__name__\":\"smoke_metric\",\"job\":\"smoke\"},\"samples\":[[$$((now-20000)),1],[$$((now-10000)),2],[$$now,3]]}]}" \
	  "$(BASE_URL)/write" | grep -q '"accepted":3' \
	  || { echo "run-all: POST /write did not accept the 3 samples" >&2; exit 1; }; \
	curl -fs --max-time 5 -G --data-urlencode 'q=smoke_metric{job="smoke"}' --data-urlencode "time=$$now" \
	  "$(BASE_URL)/query" | grep -q '"value":\[[0-9]*,"3.0"\]' \
	  || { echo "run-all: GET /query did not return the newest sample (3)" >&2; exit 1; }; \
	curl -fs --max-time 5 -X POST -H 'Content-Type: application/json' \
	  -d '{"id":"smoke-1","title":"smoke test document","body":"written by make run-all"}' \
	  "$(BASE_URL)/docs?refresh=wait_for" | grep -q '"result":"created"' \
	  || { echo "run-all: POST /docs?refresh=wait_for did not create smoke-1" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/search?q=smoke" | grep -q '"_id":"smoke-1"' \
	  || { echo "run-all: GET /search?q=smoke did not find smoke-1" >&2; exit 1; }; \
	metrics=$$(curl -fs --max-time 5 "$(BASE_URL)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^tsdb_samples_appended_total 3$$' \
	  || { echo "run-all: /metrics does not count the 3 samples" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^search_docs_total{result="created"} 1$$' \
	  || { echo "run-all: /metrics does not count the document" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) accepted 3 samples, returned the newest from /query, indexed smoke-1 with refresh=wait_for, found it with /search and counted both on /metrics"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=stores --cov-report=term --cov-report=xml:coverage.xml
