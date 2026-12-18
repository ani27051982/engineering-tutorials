# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/caching-layers/hot-keys).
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

# Start the hot-key-aware cache API (16 nodes, near cache, key splitting, /hot, /metrics)
# on 127.0.0.1:18115 (Ctrl-C to stop).
run:
	$(PYTHON) -m hotkeys.http_api

# (a) deterministic virtual-clock simulation (also in golden/load_simulation.json),
# (b) a short real HTTP run on a free port that checks correctness only.
load-test:
	$(PYTHON) -m hotkeys.loadtest

# Run the five worked examples (they finish on their own), then a real smoke
# check of the server from `make run`: start it in the background, wait up to
# 20 s for /health, read an item (from the origin), write it, read it again
# with min_version=2 and require version 2, like it, require /hot to answer and
# /metrics to count the write and the like, then stop the server (the trap
# kills it however the recipe ends). It refuses to start if something already
# answers on the port, so it never checks the wrong server.
SERVE_CMD = $(PYTHON) -m hotkeys.http_api
BASE_URL = http://127.0.0.1:18115

run-all:
	$(PYTHON) -m hotkeys.demo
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
	curl -fs --max-time 5 -o /dev/null -D - "$(BASE_URL)/items/smoke-1" | grep -qi '^X-Cache-Source: origin' \
	  || { echo "run-all: the first GET /items/smoke-1 was not read from the origin" >&2; exit 1; }; \
	curl -fs --max-time 5 -X PUT "$(BASE_URL)/items/smoke-1" | grep -q '"version":2' \
	  || { echo "run-all: PUT /items/smoke-1 did not write version 2" >&2; exit 1; }; \
	curl -fs --max-time 5 -o /dev/null -D - "$(BASE_URL)/items/smoke-1?min_version=2" | grep -qi '^X-Item-Version: 2' \
	  || { echo "run-all: GET /items/smoke-1?min_version=2 did not return version 2" >&2; exit 1; }; \
	curl -fs --max-time 5 -X POST "$(BASE_URL)/like/smoke-1" | grep -q '"likes"' \
	  || { echo "run-all: POST /like/smoke-1 failed" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/hot" | grep -q '"threshold_per_s":200' \
	  || { echo "run-all: GET /hot failed" >&2; exit 1; }; \
	metrics=$$(curl -fs --max-time 5 "$(BASE_URL)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^hotkey_events_total{event="writes"} 1$$' \
	  || { echo "run-all: /metrics does not count the write" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^hotkey_events_total{event="likes"} 1$$' \
	  || { echo "run-all: /metrics does not count the like" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) read smoke-1 from the origin, wrote version 2, read it back with min_version=2, counted a like, answered /hot and counted both on /metrics"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=hotkeys --cov-report=term --cov-report=xml:coverage.xml
