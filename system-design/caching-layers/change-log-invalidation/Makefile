# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus run,
# run-all and load-test. This folder is a self-contained Maven project (no parent POM).
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java
MAIN = com.tutorials.changelog.ChangeLogApplication
EXAMPLES = com.tutorials.changelog.examples.Examples
PORT = 18150

.PHONY: test test-unit test-integration test-regression golden clean run run-all examples load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the worked examples
# (src/main/java/com/tutorials/changelog/examples/Examples.java) and the load simulation.
# Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the simulation on a virtual clock (six ways to delete keys, with and without a stop of
# the invalidator; numbers also in golden/load_test.json), then (b) a short real HTTP run on a
# free port that kills and restarts the invalidator and checks correctness, not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.changelog.sim.LoadTestMain

# Compile and start the catalogue: an in-memory database with a commit log, three cache nodes
# and the invalidator, behind the HTTP API on 127.0.0.1:18150 (Ctrl-C to stop).
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

# The five worked examples as JSON, one line each (the same content as the golden files).
examples:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(EXAMPLES)

SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(BASE)/health

# run-all: run every worked example, then a real smoke check: start the server in the
# background, wait up to 20 s for SERVE_URL to answer, write an item and read it twice (a miss,
# then a hit), let an app server die right after its commit, wait until the log has repaired
# the cache, read /metrics, then stop the server (the trap stops it however the recipe ends).
# It refuses to start if something already answers on that address, so it never checks the
# wrong server.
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
	curl -fs --max-time 5 -X PUT "$(BASE)/items/smoke-1" -d '{"value":"red","category":"smoke"}' > /dev/null \
	  || { echo "run-all: PUT /items/smoke-1 failed" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/items/smoke-1" | grep -q '"value":"red".*"source":"database"' \
	  || { echo "run-all: the first read did not come from the database" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/items/smoke-1" | grep -q '"value":"red".*"source":"cache"' \
	  || { echo "run-all: the second read did not come from the cache" >&2; exit 1; }; \
	echo "OK: a miss, then a hit"; \
	curl -fs --max-time 5 -X POST "$(BASE)/admin/app/crash-next-write" > /dev/null \
	  || { echo "run-all: POST /admin/app/crash-next-write failed" >&2; exit 1; }; \
	curl -s --max-time 5 -X PUT "$(BASE)/items/smoke-1" -d '{"value":"blue"}' | grep -q 'crashed at COMMITTED' \
	  || { echo "run-all: the write did not die after its commit" >&2; exit 1; }; \
	curl -fs --max-time 5 -X POST "$(BASE)/admin/drain" | grep -q 'true' \
	  || { echo "run-all: the invalidator did not catch up" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/items/smoke-1" | grep -q '"value":"blue"' \
	  || { echo "run-all: the old value is still served" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/check" | grep -q '"staleKeys":\[\]' \
	  || { echo "run-all: a cached key differs from the database" >&2; exit 1; }; \
	echo "OK: an app server died after its commit, and the log repaired the cache"; \
	curl -fs --max-time 2 "$(BASE)/metrics" | grep -q '^db_writes_total 2' \
	  || { echo "run-all: /metrics does not count the two writes" >&2; exit 1; }; \
	echo "OK: GET /metrics"
