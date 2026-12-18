# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/scalability/auto-scaling).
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

# Start the live fleet, metrics pipeline and controller behind the HTTP API
# (POST /work, POST /load, GET /state, GET /decisions, PUT /config,
# POST /faults, /health, /metrics) on 127.0.0.1:18134 (Ctrl-C to stop).
run:
	$(PYTHON) -m autoscaler.http_api

# (a) the deterministic virtual-clock tables (also in golden/load_simulation.json),
# (b) a real HTTP burst on a free port that checks the controller scaled up and
# back down, lost nothing and that /metrics agrees (timings are machine-dependent).
load-test:
	$(PYTHON) -m autoscaler.loadtest

# Run the six worked examples (they finish on their own), then a real smoke
# check of the server from `make run`: start it in the background, wait up to
# 20 s for /health, send one POST /work, ask the server for a burst with
# POST /load, require /state to show more than one ready instance within 15 s
# and then to settle back at one within 30 s, require /metrics to count the
# scale-up and scale-down, then stop the server (the trap kills it however the
# recipe ends). It refuses to start if something already answers on the port,
# so it never checks the wrong server.
SERVE_CMD = $(PYTHON) -m autoscaler.http_api
BASE_URL = http://127.0.0.1:18134
CURL = curl -fs --max-time 5 -H "Content-Type: application/json"

run-all:
	$(PYTHON) -m autoscaler.demo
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
	work=$$($(CURL) -X POST "$(BASE_URL)/work" -H "X-Request-ID: smoke-1" -d '{"io_ms": 10}') \
	  || { echo "run-all: POST /work failed" >&2; exit 1; }; \
	echo "$$work" | grep -q '"instance":"i-0001"' || { echo "run-all: unexpected POST /work answer: $$work" >&2; exit 1; }; \
	$(CURL) -o /dev/null -X POST "$(BASE_URL)/load" -d '{"requests": 1500, "concurrency": 24, "io_ms": 40}' \
	  || { echo "run-all: POST /load failed" >&2; exit 1; }; \
	i=0; until $(CURL) "$(BASE_URL)/state" | grep -q '"ready":\([2-9]\|10\)[,}]'; do \
	  i=$$((i+1)); [ $$i -lt 75 ] || { echo "run-all: the fleet did not scale up within 15 s" >&2; exit 1; }; \
	  sleep 0.2; \
	done; \
	i=0; until $(CURL) "$(BASE_URL)/state" | grep -q '"desired":1,.*"settled":true'; do \
	  i=$$((i+1)); [ $$i -lt 150 ] || { echo "run-all: the fleet did not scale back to 1 within 30 s" >&2; exit 1; }; \
	  sleep 0.2; \
	done; \
	up=$$($(CURL) "$(BASE_URL)/state" | sed -n 's/.*"peak_ready":\([0-9]*\).*/\1/p'); \
	metrics=$$(curl -fs --max-time 5 "$(BASE_URL)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^autoscaler_scale_events_total{direction="up"} [1-9]' \
	  || { echo "run-all: /metrics does not count a scale-up" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^autoscaler_scale_events_total{direction="down"} [1-9]' \
	  || { echo "run-all: /metrics does not count a scale-down" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^work_requests_total{result="ok"} 1501$$' \
	  || { echo "run-all: /metrics does not count 1501 served requests" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) served POST /work, scaled from 1 to a peak of $$up ready under a burst of 1500 requests, scaled back to 1, and /metrics counted both scale events and all 1501 requests"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=autoscaler --cov-report=term --cov-report=xml:coverage.xml
