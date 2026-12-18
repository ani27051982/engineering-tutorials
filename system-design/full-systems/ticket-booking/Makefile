# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus golden,
# run, run-all and load-test.
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java -Dsun.net.httpserver.nodelay=true
MAIN = com.tutorials.tickets.TicketApplication
PORT = 18143

.PHONY: test test-unit test-integration test-regression golden clean run run-all load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the worked examples in
# src/main/java/com/tutorials/tickets/examples/. Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic flash sale on a virtual clock (1,000,000 people and 500 bots for
# 50,000 seats, five configurations; numbers also in golden/load_test.json), then (b) a
# short real HTTP run on a free port that checks correctness, not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.tickets.loadtest.LoadTestMain

# Compile and start the ticket service on 127.0.0.1:18143 (Ctrl-C to stop): seat maps,
# holds, bookings, the waiting room, GET /metrics and the rest of the API in the README.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

SERVE_PREP = $(MVN) -q compile
SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(BASE)/health

# run-all: print every worked example (the same output as the golden files), then a smoke
# check of the server: start it in the background, wait up to 20 s for SERVE_URL to answer
# on loopback, read a seat map, hold two seats, book them (tickets issued), resend the
# booking with the same Idempotency-Key, check the audit and the metrics, then stop it (the
# trap stops it however the recipe ends). It refuses to start if something already
# answers on that address, so it never checks the wrong server.
run-all:
	@$(SERVE_PREP) || exit 1; \
	$(JAVA) -cp target/classes com.tutorials.tickets.examples.Scenarios || exit 1; \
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
	curl -fs --max-time 5 "$(BASE)/shows/shw-mum-1/seats" | grep -q '"free":168' \
	  || { echo "run-all: GET /shows/shw-mum-1/seats did not show 168 free seats" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/shows/shw-mum-1/seats shows 168 free seats"; \
	hold=$$(curl -fs --max-time 5 -X POST "$(BASE)/holds" -H 'Content-Type: application/json' \
	  -d '{"userId":"smoke-1","showId":"shw-mum-1","seats":["E7","E8"]}' | sed -n 's/.*"holdToken":"\([^"]*\)".*/\1/p'); \
	[ -n "$$hold" ] || { echo "run-all: POST /holds did not hold E7, E8" >&2; exit 1; }; \
	echo "OK: POST $(BASE)/holds held E7, E8"; \
	body="{\"userId\":\"smoke-1\",\"showId\":\"shw-mum-1\",\"holdToken\":\"$$hold\"}"; \
	curl -fs --max-time 10 -X POST "$(BASE)/bookings" -H 'Content-Type: application/json' \
	  -H 'Idempotency-Key: smoke-key-1' -d "$$body" | grep -q '"status":"CONFIRMED".*"ticketId":"bk-1-E8"' \
	  || { echo "run-all: POST /bookings did not confirm with tickets" >&2; exit 1; }; \
	echo "OK: POST $(BASE)/bookings confirmed bk-1 with 2 signed tickets"; \
	curl -fs --max-time 10 -i -X POST "$(BASE)/bookings" -H 'Content-Type: application/json' \
	  -H 'Idempotency-Key: smoke-key-1' -d "$$body" | grep -qi '^Idempotent-Replayed: true' \
	  || { echo "run-all: resending the booking did not replay it" >&2; exit 1; }; \
	echo "OK: the same Idempotency-Key replayed bk-1"; \
	curl -fs --max-time 5 "$(BASE)/audit" | grep -q '"ok":true' \
	  || { echo "run-all: GET /audit is not clean" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/audit is clean"; \
	curl -fs --max-time 5 "$(BASE)/metrics" | grep -q '^tickets_seats_sold_twice 0$$' \
	  || { echo "run-all: GET /metrics does not report tickets_seats_sold_twice 0" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/metrics reports tickets_seats_sold_twice 0"
