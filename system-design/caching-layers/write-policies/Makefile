# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus run,
# run-all and load-test. This folder is a self-contained Maven project (no parent POM).
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java
MAIN = com.tutorials.writepolicies.WritePoliciesApplication
EXAMPLES = com.tutorials.writepolicies.examples.Examples
PORT = 18112

.PHONY: test test-unit test-integration test-regression golden clean run run-all examples load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the deterministic scenarios in
# src/main/java/com/tutorials/writepolicies/examples/Examples.java and the load simulation.
# Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic simulation on a virtual clock (eight policies, a 95/5 and a 50/50
# hot-key workload, a cache node crash; numbers also in golden/load_test.json), then (b) a
# short real HTTP run on a free port that checks correctness (read-your-writes, no lost
# writes after a flush, /metrics agrees), not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.writepolicies.sim.LoadTestMain

# Compile and start one deployment per policy (slow in-memory database, three cache nodes
# on a consistent-hash ring) behind the HTTP API on 127.0.0.1:18112 (Ctrl-C to stop).
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

# The five worked examples, printed as JSON (the same output as the golden files).
examples:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(EXAMPLES)

SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
SERVE_URL = http://127.0.0.1:$(PORT)/health
BASE = http://127.0.0.1:$(PORT)

# run-all: run every worked example, then a real smoke check: start the server in the
# background, wait up to 20 s for SERVE_URL to answer, write an item with write-back and
# read it back, wait until the background flush put it in the database, write and read an
# item through cache-aside twice (a miss, then a hit), read /metrics, then stop the server
# (the trap stops it however the recipe ends). It refuses to start if something already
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
	curl -fs --max-time 5 -X PUT "$(BASE)/items/smoke-1?policy=write-back" -H 'Content-Type: application/json' \
	  -d '{"value":"blue"}' | grep -q '"source":"cache-dirty"' \
	  || { echo "run-all: PUT /items/smoke-1?policy=write-back failed" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/items/smoke-1?policy=write-back" | grep -q '"value":"blue"' \
	  || { echo "run-all: GET /items/smoke-1?policy=write-back did not return the write" >&2; exit 1; }; \
	echo "OK: PUT then GET /items/smoke-1 with write-back (acknowledged from the cache)"; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs --max-time 2 "$(BASE)/stats?policy=write-back" | grep -q '"dirtyEntries":0,'; then break; fi; \
	  sleep 0.25; i=$$((i+1)); \
	done; \
	[ $$i -lt 40 ] || { echo "run-all: the write-back record was not flushed within 10 s" >&2; exit 1; }; \
	echo "OK: the background flush wrote it to the database"; \
	curl -fs --max-time 5 -X PUT "$(BASE)/items/smoke-2?policy=cache-aside" -H 'Content-Type: application/json' \
	  -d '{"value":"red"}' > /dev/null || { echo "run-all: PUT with cache-aside failed" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/items/smoke-2?policy=cache-aside" | grep -q '"source":"db"' \
	  || { echo "run-all: the first cache-aside read did not miss" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/items/smoke-2?policy=cache-aside" | grep -q '"source":"cache"' \
	  || { echo "run-all: the second cache-aside read did not hit" >&2; exit 1; }; \
	echo "OK: cache-aside missed, filled, then hit"; \
	curl -fs --max-time 2 "$(BASE)/metrics" | grep -q '^cache_requests_total{policy="cache-aside",op="read",result="ok"} 2' \
	  || { echo "run-all: /metrics does not count the two cache-aside reads" >&2; exit 1; }; \
	echo "OK: GET /metrics"
