# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Author: Animesh Kumar Dubey
PYTHON ?= python3
PYTEST = $(PYTHON) -m pytest

.PHONY: test test-unit test-integration test-regression golden report run run-all load-test coverage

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

# Prints the key-movement report (how many keys move when a node is added).
report:
	$(PYTEST) -m integration tests/integration/test_key_movement_report.py -s

# Start the router service (versioned shard map, /metrics) on 127.0.0.1:18006 (Ctrl-C to stop).
run:
	$(PYTHON) -m sharding.service

# (a) deterministic virtual-clock simulation (also in golden/load_test.json),
# (b) a short real HTTP run on a free port that checks correctness only.
load-test:
	$(PYTHON) -m sharding.loadtest

# Run every demo that finishes on its own, then check that the server from
# `make run` starts and answers GET /metrics on its port.
SERVE_CMD = $(PYTHON) -m sharding.service
SERVE_URL = http://127.0.0.1:18006/metrics

run-all:
	$(PYTHON) -m sharding.report
	$(PYTHON) -m sharding.skew
	$(PYTHON) -m sharding.demo
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then echo "OK: the server answered $(SERVE_URL)"; exit 0; fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=sharding --cov-report=term --cov-report=xml:coverage.xml
