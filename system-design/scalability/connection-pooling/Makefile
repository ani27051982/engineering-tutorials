# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus golden,
# run, run-all and load-test.
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java -Dsun.net.httpserver.nodelay=true
MAIN = com.tutorials.pool.PoolApplication
PORT = 18136

.PHONY: test test-unit test-integration test-regression golden clean run run-all load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the worked examples in
# src/main/java/com/tutorials/pool/examples/. Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic load simulation on a virtual clock (10 instances, 3,500 queries/s,
# a burst and a failover; numbers also in golden/load_test.json), then (b) a short real
# HTTP run on a free port that checks correctness, not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.pool.sim.LoadTestMain

# Compile and start the service on 127.0.0.1:18136 (Ctrl-C to stop): POST /orders,
# GET /orders/{user}, GET /pools, GET /metrics and the rest of the API in the README.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

SERVE_PREP = $(MVN) -q compile
SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(BASE)/health

# run-all: print every worked example (the same numbers as the golden files), then a smoke
# check of the server: start it in the background, wait up to 20 s for SERVE_URL to answer
# on loopback, place one order, read it back, check the pools and the metrics, then stop it
# (the trap stops it however the recipe ends). It refuses to start if something already
# answers on that address, so it never checks the wrong server.
run-all:
	@$(SERVE_PREP) || exit 1; \
	$(JAVA) -cp target/classes com.tutorials.pool.examples.Scenarios || exit 1; \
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
	  -d '{"user":"smoke-user","item":"smoke-item"}' | grep -q '"lsn":' \
	  || { echo "run-all: POST /orders did not write" >&2; exit 1; }; \
	echo "OK: POST $(BASE)/orders wrote a row"; \
	curl -fs --max-time 10 "$(BASE)/orders/smoke-user" | grep -q '"smoke-item"' \
	  || { echo "run-all: GET /orders/smoke-user did not read its own write" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/orders/smoke-user read its own write"; \
	curl -fs --max-time 5 "$(BASE)/pools" | grep -q '"pool":"reports"' \
	  || { echo "run-all: GET /pools failed" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/pools"; \
	curl -fs --max-time 5 "$(BASE)/metrics" | grep -q '^pool_connections{pool="s0-primary",server="s0-primary",state="idle"} ' \
	  || { echo "run-all: GET /metrics does not report pool_connections" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/metrics reports pool_connections"
