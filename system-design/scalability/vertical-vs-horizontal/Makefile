# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/scalability/vertical-vs-horizontal).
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

# Start one catalogue replica (1,000 products, striped locks, two lagging
# replicas, node cache, /metrics) on 127.0.0.1:18131 (Ctrl-C to stop).
run:
	$(PYTHON) -m scaling.http_api

# (a) deterministic virtual-clock ramps of six setups (also in golden/load_simulation.json),
# (b) two short real HTTP runs (one global lock, 64 striped locks) on a free port that check correctness.
load-test:
	$(PYTHON) -m scaling.loadtest

# Run the five worked examples (they finish on their own), then a real smoke
# check of the server from `make run`: start it in the background, wait up to
# 20 s for /health, place one order for p0001, read it back with the order's
# LSN (read_your_writes) and require the new stock, ask /plan for a decision,
# require /metrics to count the order, then stop the server (the trap kills it
# however the recipe ends). It refuses to start if something already answers
# on the port, so it never checks the wrong server.
SERVE_CMD = $(PYTHON) -m scaling.http_api
BASE_URL = http://127.0.0.1:18131
ORDER_BODY = {"items": [{"product_id": "p0001", "qty": 3}]}

run-all:
	$(PYTHON) -m scaling.demo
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
	lsn=$$(curl -fs --max-time 5 -X POST "$(BASE_URL)/orders" -H "Content-Type: application/json" \
	  -H "X-Request-ID: smoke-order" -d '$(ORDER_BODY)' -D - -o /dev/null | tr -d '\r' | sed -n 's/^[Xx]-[Ll][Ss][Nn]: //p'); \
	[ -n "$$lsn" ] || { echo "run-all: POST /orders did not place the order" >&2; exit 1; }; \
	curl -fs --max-time 5 -H "X-Min-LSN: $$lsn" "$(BASE_URL)/products/p0001?consistency=read_your_writes" \
	  | grep -q '"stock":997' || { echo "run-all: reading back with the order's LSN did not show stock 997" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/plan?rps=40000" | grep -q '"choice":"horizontal"' \
	  || { echo "run-all: /plan?rps=40000 did not answer horizontal" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/metrics" | grep -q '^catalog_orders_total{result="placed"} 1$$' \
	  || { echo "run-all: /metrics does not count the order" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) placed an order (LSN $$lsn), read it back at that LSN (stock 997), answered /plan and counted the order on /metrics"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=scaling --cov-report=term --cov-report=xml:coverage.xml
