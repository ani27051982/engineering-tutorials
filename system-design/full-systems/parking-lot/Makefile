# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus golden,
# run, run-all and load-test.
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java -Dsun.net.httpserver.nodelay=true
MAIN = com.tutorials.parking.ParkingApplication
PORT = 18140

.PHONY: test test-unit test-integration test-regression golden clean run run-all load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the worked examples in
# src/main/java/com/tutorials/parking/examples/Scenarios.java. Review the diff before
# committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic load test on a virtual clock: the morning rush (5 sites, 20 gates,
# six configurations) and a booking burst against one garage (five designs at three rates);
# numbers also in golden/load_test.json. (b) a short real HTTP run on a free port: about
# 2,900 requests from 16 concurrent clients with payment timeouts injected, checking that no
# spot is double-assigned, nothing is charged twice and every ticket exits once.
# HTTP_RUNS=10 repeats (b).
HTTP_RUNS ?= 1
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.parking.loadtest.LoadTestMain $(HTTP_RUNS)

# Compile and start the parking service for three demo sites on 127.0.0.1:18140 (Ctrl-C to
# stop): POST /sites/{site}/entries, POST /sites/{site}/exits, GET /search, GET /metrics and
# the rest of the API in the README.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

SERVE_PREP = $(MVN) -q compile
SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(BASE)/health

# run-all: print every worked example (the same output as the golden files), then a smoke
# check of the server: start it in the background, wait up to 20 s for SERVE_URL to answer
# on loopback, park a car, resend the same entry (it must be replayed, not a second ticket),
# move the clock 110 minutes, make the provider time out after charging, exit (charged once),
# resend the exit (replayed), check the audit and the metrics, then stop it (the trap stops
# it however the recipe ends). It refuses to start if something already answers on that
# address, so it never checks the wrong server.
run-all:
	@$(SERVE_PREP) || exit 1; \
	$(JAVA) -cp target/classes com.tutorials.parking.examples.Scenarios || exit 1; \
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
	entry='{"gateId":"E1","plate":"SMOKE1","vehicleType":"car","electric":true,"wantsCharging":true}'; \
	ticket=$$(curl -fs --max-time 5 -X POST "$(BASE)/sites/s1/entries" -H 'Content-Type: application/json' \
	  -H 'Idempotency-Key: smoke-entry-1' -d "$$entry" | grep -o '"ticketId":"[^"]*"' | cut -d'"' -f4); \
	[ -n "$$ticket" ] || { echo "run-all: POST /sites/s1/entries issued no ticket" >&2; exit 1; }; \
	echo "OK: POST $(BASE)/sites/s1/entries issued $$ticket"; \
	curl -fs --max-time 5 -D - -o /dev/null -X POST "$(BASE)/sites/s1/entries" -H 'Content-Type: application/json' \
	  -H 'Idempotency-Key: smoke-entry-1' -d "$$entry" | grep -qi '^Idempotent-Replayed: true' \
	  || { echo "run-all: the resent entry was not replayed" >&2; exit 1; }; \
	echo "OK: the resent entry was replayed (no second ticket)"; \
	curl -fs --max-time 5 -X POST "$(BASE)/admin/clock" -H 'Content-Type: application/json' \
	  -d '{"advanceSeconds":6600}' > /dev/null || { echo "run-all: POST /admin/clock failed" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/tickets/$$ticket/quote?kWh=10" | grep -q '"dueMinor":1050' \
	  || { echo "run-all: the quote after 110 min and 10 kWh is not 1050" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/tickets/$$ticket/quote?kWh=10 says 1050 due"; \
	curl -fs --max-time 5 -X POST "$(BASE)/admin/faults" -H 'Content-Type: application/json' \
	  -d '{"timeoutAfterCharge":1.0}' > /dev/null || { echo "run-all: POST /admin/faults failed" >&2; exit 1; }; \
	exit_body="{\"gateId\":\"X1\",\"ticketId\":\"$$ticket\",\"kWh\":10}"; \
	curl -fs --max-time 10 -X POST "$(BASE)/sites/s1/exits" -H 'Content-Type: application/json' \
	  -H 'Idempotency-Key: smoke-exit-1' -d "$$exit_body" | grep -q '"chargedMinor":1050' \
	  || { echo "run-all: the exit did not charge 1050" >&2; exit 1; }; \
	echo "OK: POST $(BASE)/sites/s1/exits charged 1050 although the provider timed out after charging"; \
	curl -fs --max-time 5 -D - -o /dev/null -X POST "$(BASE)/sites/s1/exits" -H 'Content-Type: application/json' \
	  -H 'Idempotency-Key: smoke-exit-1' -d "$$exit_body" | grep -qi '^Idempotent-Replayed: true' \
	  || { echo "run-all: the resent exit was not replayed" >&2; exit 1; }; \
	echo "OK: the resent exit was replayed"; \
	curl -fs --max-time 5 "$(BASE)/admin/audit" | grep -q '"doubleAssignedSpots":0,"doubleCharges":0' \
	  || { echo "run-all: the audit found a double assignment or a double charge" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/admin/audit" | grep -q '"charges":1,' \
	  || { echo "run-all: the provider charged more than once" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/admin/audit shows one charge, no double charges, no double-assigned spots"; \
	curl -fs --max-time 5 "$(BASE)/metrics" | grep -Eq '^parking_entries_total\{.*result="ok".*\} 1' \
	  || { echo "run-all: GET /metrics does not count the entry" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/metrics" | grep -Eq '^parking_spots\{floor="0",site="s1",state="free",type="ev"\} ' \
	  || { echo "run-all: GET /metrics has no occupancy per floor and type" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/metrics counts the entry and shows occupancy per floor and type"
