# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/messaging/rabbitmq-routing).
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

# Start the broker's HTTP API (exchanges, queues, bindings, publish, get, ack,
# /metrics) on 127.0.0.1:18127 (Ctrl-C to stop).
run:
	$(PYTHON) -m amqp_broker.http_api

# (a) deterministic virtual-clock simulation (also in golden/load_simulation.json),
# (b) the topic matcher timed on this machine, (c) a short real HTTP run on a
# free port that checks correctness (nothing lost, nothing acked twice) only.
load-test:
	$(PYTHON) -m amqp_broker.loadtest

# Run the six worked examples (they finish on their own), then a real smoke
# check of the server from `make run`: start it in the background, wait up to
# 20 s for /health, publish one persistent message to the topic exchange
# "events" with key orders.eu.created, require it to route to eu-orders with a
# confirm of "ack", get it from eu-orders, ack it, require /metrics to count
# the ack, then stop the server (the trap kills it however the recipe ends).
# It refuses to start if something already answers on the port, so it never
# checks the wrong server.
SERVE_CMD = $(PYTHON) -m amqp_broker.http_api
BASE_URL = http://127.0.0.1:18127
SMOKE_BODY = {"routing_key": "orders.eu.created", "body": "smoke-1", "properties": {"delivery_mode": 2}}
CURL = curl -fs --max-time 5 -H "Content-Type: application/json" -H "X-Channel: smoke"

run-all:
	$(PYTHON) -m amqp_broker.demo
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
	pub=$$($(CURL) -X POST "$(BASE_URL)/exchanges/events/publish" -d '$(SMOKE_BODY)') \
	  || { echo "run-all: POST /exchanges/events/publish failed" >&2; exit 1; }; \
	echo "$$pub" | grep -q '"routed":\["eu-orders"' && echo "$$pub" | grep -q '"confirm":"ack"' \
	  || { echo "run-all: the message did not route to eu-orders with a confirm: $$pub" >&2; exit 1; }; \
	got=$$($(CURL) -X POST "$(BASE_URL)/queues/eu-orders/get" -d '{"count": 1}') \
	  || { echo "run-all: POST /queues/eu-orders/get failed" >&2; exit 1; }; \
	echo "$$got" | grep -q '"body":"smoke-1"' || { echo "run-all: eu-orders did not hand back the message: $$got" >&2; exit 1; }; \
	tag=$$(echo "$$got" | sed -n 's/.*"delivery_tag":\([0-9]*\).*/\1/p'); \
	$(CURL) -o /dev/null -X POST "$(BASE_URL)/ack" -d "{\"delivery_tag\": $$tag}" \
	  || { echo "run-all: POST /ack failed" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE_URL)/metrics" | grep -q '^amqp_messages_acked_total{queue="eu-orders"} 1$$' \
	  || { echo "run-all: /metrics does not count the ack on eu-orders" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) routed orders.eu.created to eu-orders, confirmed it, delivered it, and /metrics counted the ack"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=amqp_broker --cov-report=term --cov-report=xml:coverage.xml
