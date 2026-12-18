# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/databases/sql-vs-nosql).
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

# Start the shop API over all four models (?model=sql|document|wide|graph, reads also
# accept all) with /metrics on 127.0.0.1:18117 (Ctrl-C to stop).
run:
	$(PYTHON) -m sqlnosql.http_api

# (a) deterministic virtual-clock simulation (also in golden/load_simulation.json),
# (b) a short real HTTP run on a free port that checks correctness only.
load-test:
	$(PYTHON) -m sqlnosql.loadtest

# Run the five worked examples (they finish on their own), then a real smoke
# check of the server from `make run`: start it in the background, wait up to
# 20 s for /health, read an order history on the wide model, place an order with
# an Idempotency-Key (201), send it again (200, the same order), require it in the
# history, require all four models to give the same top sellers, and require
# /metrics to count the order and the retry; then stop the server (the trap
# kills it however the recipe ends). It refuses to start if something already
# answers on the port, so it never checks the wrong server.
SERVE_CMD = $(PYTHON) -m sqlnosql.http_api
BASE_URL = http://127.0.0.1:18117
ORDER = {"user_id":"u0054","items":[{"product_id":"p0058","qty":2}]}

run-all:
	$(PYTHON) -m sqlnosql.demo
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
	curl -fs --max-time 5 -o /dev/null -D - "$(BASE_URL)/users/u0054/orders?model=wide" | grep -qi '^X-Round-Trips: 1' \
	  || { echo "run-all: GET /users/u0054/orders?model=wide was not one round trip" >&2; exit 1; }; \
	curl -fs --max-time 5 -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
	  -H 'Idempotency-Key: smoke-1' -d '$(ORDER)' "$(BASE_URL)/orders?model=wide" | grep -q '^201$$' \
	  || { echo "run-all: POST /orders?model=wide did not answer 201" >&2; exit 1; }; \
	curl -fs --max-time 5 -X POST -H 'Content-Type: application/json' -H 'Idempotency-Key: smoke-1' \
	  -d '$(ORDER)' "$(BASE_URL)/orders?model=wide" | grep -q '"duplicate":true,"order_id":"w000001"' \
	  || { echo "run-all: the retried order did not return the first order w000001" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/users/u0054/orders?model=wide" | grep -q '"order_id":"w000001"' \
	  || { echo "run-all: order w000001 is not in the order history" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/categories/books/top-sellers?model=all" | grep -q '"same_answer":true' \
	  || { echo "run-all: the four models disagree on the top sellers" >&2; exit 1; }; \
	metrics=$$(curl -fs --max-time 5 "$(BASE_URL)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^db_operations_total{model="wide",op="place_order",outcome="ok"} 1$$' \
	  || { echo "run-all: /metrics does not count the order" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^db_operations_total{model="wide",op="place_order",outcome="duplicate"} 1$$' \
	  || { echo "run-all: /metrics does not count the retry" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) read an order history in 1 round trip, placed order w000001 on the wide model, answered the retry with the same order, listed it in the history, gave the same top sellers on all four models and counted the order and the retry on /metrics"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=sqlnosql --cov-report=term --cov-report=xml:coverage.xml
