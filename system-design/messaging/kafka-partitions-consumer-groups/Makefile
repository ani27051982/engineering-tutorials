# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus golden,
# run, run-all and load-test.
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java -Dsun.net.httpserver.nodelay=true
MAIN = com.tutorials.kafka.KafkaApplication
PORT = 18126

.PHONY: test test-unit test-integration test-regression golden clean run run-all load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the worked examples in
# src/main/java/com/tutorials/kafka/examples/Scenarios.java. Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic simulation on a virtual clock (20,000 records/s for 15 s with a
# broker crash and a consumer crash; numbers also in golden/load_test.json), then (b) a
# short real HTTP run on a free port that checks correctness, not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.kafka.sim.LoadTestMain

# Compile and start the broker on 127.0.0.1:18126 (Ctrl-C to stop): produce, consume,
# commit, GET /metrics and the rest of the API in the README.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

SERVE_PREP = $(MVN) -q compile
SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(BASE)/health

# run-all: print every worked example (the same output as the golden files), then a smoke
# check of the server: start it in the background, wait up to 20 s for SERVE_URL to answer
# on loopback, produce two records with acks=all, join a consumer group, poll them back,
# commit, check the group's lag is 0 and that GET /metrics reports that lag, then stop it
# (the trap stops it however the recipe ends). It refuses to start if something already
# answers on that address, so it never checks the wrong server.
run-all:
	@$(SERVE_PREP) || exit 1; \
	$(JAVA) -cp target/classes com.tutorials.kafka.examples.Scenarios || exit 1; \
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
	curl -fs --max-time 10 -X POST "$(BASE)/topics/events/produce" -H 'Content-Type: application/json' \
	  -d '{"acks":"all","records":[{"key":"user-1","value":"login"},{"key":"user-1","value":"logout"}]}' \
	  | grep -q '"offset":1,"error":"NONE"' \
	  || { echo "run-all: POST /topics/events/produce did not write both records" >&2; exit 1; }; \
	echo "OK: POST $(BASE)/topics/events/produce wrote 2 records with acks=all"; \
	curl -fs --max-time 10 -X POST "$(BASE)/groups/smoke/members" -H 'Content-Type: application/json' \
	  -d '{"topics":["events"]}' | grep -q '"memberId":"member-1"' \
	  || { echo "run-all: joining group smoke failed" >&2; exit 1; }; \
	curl -fs --max-time 10 -X POST "$(BASE)/groups/smoke/members/member-1/poll" -H 'Content-Type: application/json' \
	  -d '{"max":10}' | grep -q '"value":"logout"' \
	  || { echo "run-all: poll did not return the records" >&2; exit 1; }; \
	curl -fs --max-time 10 -X POST "$(BASE)/groups/smoke/members/member-1/commit" -H 'Content-Type: application/json' \
	  -d '{}' | grep -q '"committed"' \
	  || { echo "run-all: commit failed" >&2; exit 1; }; \
	echo "OK: joined group smoke, polled both records and committed"; \
	curl -fs --max-time 5 "$(BASE)/groups/smoke" | grep -q '"totalLag":0' \
	  || { echo "run-all: GET /groups/smoke does not report lag 0" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/groups/smoke reports lag 0"; \
	curl -fs --max-time 5 "$(BASE)/metrics" | grep -q '^kafka_consumer_group_lag{group="smoke"} 0$$' \
	  || { echo "run-all: GET /metrics does not report kafka_consumer_group_lag for smoke" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/metrics reports kafka_consumer_group_lag{group=\"smoke\"} 0"
