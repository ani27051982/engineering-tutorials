# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/caching-layers/cache-consistency-checker).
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

# Start the small cache fleet and the checker that watches it over HTTP
# on 127.0.0.1:18153 (Ctrl-C to stop). Reporting ages are 1, 5 and 10 seconds here.
run:
	$(PYTHON) -m cachecheck.http_api

# (a) deterministic virtual-clock simulation (also in golden/load_simulation.json),
# (b) a short real HTTP run on a free port that checks correctness only.
load-test:
	$(PYTHON) -m cachecheck.loadtest

# Run the worked examples (they finish on their own), then a real smoke check
# of the server from `make run`: start it in the background, wait up to 20 s
# for /health, write an item and let r1 cache it, plant lost_delete, write
# again, and wait up to 20 s for the checker to report r1 with that cause. Then
# /report must say "inconsistent" and /metrics must count the wrong sample. The
# trap stops the server however the recipe ends. It refuses to start if
# something already answers on the port, so it never checks the wrong server.
SERVE_CMD = $(PYTHON) -m cachecheck.http_api
BASE_URL = http://127.0.0.1:18153

run-all:
	$(PYTHON) -m cachecheck.demo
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
	curl -fs --max-time 5 -X PUT -d '{"value":"old"}' "$(BASE_URL)/items/smoke" | grep -q '"version":1' \
	  || { echo "run-all: PUT /items/smoke did not write version 1" >&2; exit 1; }; \
	i=0; until curl -fs --max-time 5 "$(BASE_URL)/items/smoke?replica=r1" >/dev/null && \
	  curl -fs --max-time 5 "$(BASE_URL)/replicas/r1/items/smoke" | grep -q '"state":"hit"'; do \
	  i=$$((i+1)); [ $$i -lt 40 ] || { echo "run-all: r1 did not cache the item" >&2; exit 1; }; sleep 0.5; \
	done; \
	curl -fs --max-time 5 -X PUT "$(BASE_URL)/faults/lost_delete" | grep -q '"on":true' \
	  || { echo "run-all: PUT /faults/lost_delete failed" >&2; exit 1; }; \
	curl -fs --max-time 5 -X PUT -d '{"value":"new"}' "$(BASE_URL)/items/smoke" | grep -q '"version":2' \
	  || { echo "run-all: PUT /items/smoke did not write version 2" >&2; exit 1; }; \
	i=0; until curl -fs --max-time 5 "$(BASE_URL)/findings" | grep -q '"cause":"lost_delete"'; do \
	  i=$$((i+1)); [ $$i -lt 40 ] || { echo "run-all: the checker did not report the lost delete within 20 s" >&2; exit 1; }; \
	  sleep 0.5; \
	done; \
	curl -fs --max-time 5 "$(BASE_URL)/report" | grep -q '"state":"inconsistent"' \
	  || { echo "run-all: /report does not say inconsistent" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/metrics" | grep -q '^cachecheck_samples_total{age_ms="1000",replica="r1",result="wrong"} 1$$' \
	  || { echo "run-all: /metrics does not count the wrong sample" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) lost one delete on r1 on purpose; the checker found it, named lost_delete, and /report and /metrics agree"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=cachecheck --cov-report=term --cov-report=xml:coverage.xml
