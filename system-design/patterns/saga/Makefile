# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus golden,
# run, run-all and load-test.
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java -Dsun.net.httpserver.nodelay=true
MAIN = com.tutorials.saga.SagaApplication
PORT = 18101

.PHONY: test test-unit test-integration test-regression golden clean run run-all load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the worked examples in
# src/main/java/com/tutorials/saga/examples/Scenarios.java. Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic saga simulation on a virtual clock (2,000 sagas/s with faults and
# an orchestrator crash; numbers also in golden/load_test.json), then (b) a short real HTTP
# run on a free port that checks correctness, not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.saga.loadtest.LoadTestMain

# Compile and start the saga service on 127.0.0.1:18101 (Ctrl-C to stop): POST /orders,
# GET /sagas/{id}, GET /metrics and the rest of the API in the README.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

SERVE_PREP = $(MVN) -q compile
SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(BASE)/health

# run-all: print every worked example (the same output as the golden files), then a smoke
# check of the server: start it in the background, wait up to 20 s for SERVE_URL to answer
# on loopback, place one order, read its saga and the metrics, then stop it (the trap stops
# it however the recipe ends). It refuses to start if something already answers on that
# address, so it never checks the wrong server.
run-all:
	@$(SERVE_PREP) || exit 1; \
	$(JAVA) -cp target/classes com.tutorials.saga.examples.Scenarios || exit 1; \
	pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_CMD) > /dev/null & pid=$$!; \
	i=0; up=; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then up=1; break; fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	[ -n "$$up" ] || { echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1; }; \
	echo "OK: the server answered $(SERVE_URL)"; \
	curl -fs --max-time 10 -X POST "$(BASE)/orders" -H 'Content-Type: application/json' \
	  -d '{"orderId":"smoke-1","sku":"sku-1","qty":1,"amountMinor":1999}' | grep -q '"state":"COMPLETED"' \
	  || { echo "run-all: POST /orders did not complete a saga" >&2; exit 1; }; \
	echo "OK: POST $(BASE)/orders completed saga-smoke-1"; \
	curl -fs --max-time 5 "$(BASE)/sagas/saga-smoke-1" | grep -q '"consistent":true' \
	  || { echo "run-all: GET /sagas/saga-smoke-1 failed" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/sagas/saga-smoke-1"; \
	curl -fs --max-time 5 "$(BASE)/metrics" | grep -q '^saga_inconsistent 0$$' \
	  || { echo "run-all: GET /metrics does not report saga_inconsistent 0" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/metrics reports saga_inconsistent 0"
