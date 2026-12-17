# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus run,
# run-all and load-test. This folder is a self-contained Maven project (no parent POM).
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java
MAIN = com.tutorials.outbox.OutboxApplication
EXAMPLES = com.tutorials.outbox.examples.Examples
PORT = 18102

.PHONY: test test-unit test-integration test-regression golden clean run run-all examples load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the deterministic scenarios in
# src/main/java/com/tutorials/outbox/examples/Examples.java and the load simulation.
# Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic simulation on a virtual clock (polling relays 1/4/8, a short
# polling interval, log tailing (CDC), and both with faults; numbers also in
# golden/load_test.json), then (b) a short real HTTP run on a free port that checks
# correctness (every order applied exactly once downstream), not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.outbox.loadtest.LoadTestMain

# Compile and start the order service with its outbox, three polling relays, the broker
# and the inbox consumer on 127.0.0.1:18102 (Ctrl-C to stop).
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

# The five worked examples, printed as JSON (the same output as the golden files).
examples:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(EXAMPLES)

SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
SERVE_URL = http://127.0.0.1:$(PORT)/outbox/stats
BASE = http://127.0.0.1:$(PORT)

# run-all: run every worked example, then a real smoke check: start the server in the
# background, wait up to 20 s for SERVE_URL to answer, write an order, wait until the
# relays published it and the consumer applied it, read /metrics, then stop the server
# (the trap kills it however the recipe ends). It refuses to start if something already
# answers on that address, so it never checks the wrong server.
run-all:
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(MVN) -q compile || exit 1; \
	$(JAVA) -cp target/classes $(EXAMPLES) > /dev/null || { echo "run-all: the examples failed" >&2; exit 1; }; \
	echo "OK: the five worked examples ran"; \
	$(SERVE_CMD) > /dev/null & pid=$$!; \
	i=0; up=; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then up=1; break; fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	[ -n "$$up" ] || { echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1; }; \
	echo "OK: the server answered $(SERVE_URL)"; \
	curl -fs --max-time 5 -X POST "$(BASE)/orders" -H 'Content-Type: application/json' \
	  -d '{"orderId":"smoke-1","customerId":"c-1","amountCents":1250}' > /dev/null \
	  || { echo "run-all: POST /orders failed" >&2; exit 1; }; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs --max-time 2 "$(SERVE_URL)" | grep -q '"applied":1,'; then break; fi; \
	  sleep 0.25; i=$$((i+1)); \
	done; \
	[ $$i -lt 40 ] || { echo "run-all: the order event was not applied downstream within 10 s" >&2; exit 1; }; \
	echo "OK: POST /orders was published by a relay and applied once by the consumer"; \
	curl -fs --max-time 2 "$(BASE)/metrics" | grep -q '^outbox_events_published_total' \
	  || { echo "run-all: /metrics has no outbox_events_published_total" >&2; exit 1; }; \
	echo "OK: GET /metrics"
