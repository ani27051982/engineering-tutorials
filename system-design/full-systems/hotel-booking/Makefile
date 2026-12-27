# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/full-systems/hotel-booking).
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

# Start the booking service (4 inventory shards, search cache, payments,
# idempotency store, reservations replica) behind the HTTP API on
# 127.0.0.1:18144 (Ctrl-C to stop). See hotel/http_api.py for the routes.
run:
	$(PYTHON) -m hotel.http_api

# (a) the deterministic holiday-weekend simulation (also in golden/load_simulation.json),
# (b) a real HTTP run on a free port: 16 clients, about 3,800 requests, one booking
# in five sent twice at once with the same Idempotency-Key; exits 1 if a night is
# sold beyond its allowance, a guest is booked twice, a duplicate got another
# answer, the money taken is not what the bookings say, or /metrics disagrees (timings are machine-dependent, the checks are not).
load-test:
	$(PYTHON) -m hotel.loadtest

# Run the six worked examples (they finish on their own), then a real smoke
# check of the server from `make run`: start it in the background, wait up to
# 20 s for /health, search Lisbon from the cache and from the shards, book a
# room with an Idempotency-Key, send the same request again and require the
# same reservation back (Idempotent-Replayed), read "my bookings", cancel,
# require /admin/audit to show no night over its allowance and no drift, and
# require /metrics to count the confirmation and the replay; then stop the
# server (the trap kills it however the recipe ends). It refuses to start if
# something already answers on the port, so it never checks the wrong server.
SERVE_CMD = $(PYTHON) -m hotel.http_api
BASE_URL = http://127.0.0.1:18144
CURL = curl -fs --max-time 5 -H "Content-Type: application/json"
BOOKING = {"guest_id":"smoke","hotel_id":"lis-001","room_type":"std","check_in":"2027-05-01","check_out":"2027-05-03","payment":{"mode":"pay_now","card":"tok_visa"}}

run-all:
	$(PYTHON) -m hotel.demo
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
	search=$$($(CURL) "$(BASE_URL)/search?city=lisbon&check_in=2027-05-01&check_out=2027-05-03") \
	  || { echo "run-all: GET /search failed" >&2; exit 1; }; \
	echo "$$search" | grep -q '"count":48' || { echo "run-all: unexpected search answer: $$search" >&2; exit 1; }; \
	$(CURL) "$(BASE_URL)/search?city=lisbon&check_in=2027-05-01&check_out=2027-05-03&source=db" | grep -q '"shards_asked":4' \
	  || { echo "run-all: GET /search?source=db did not ask the 4 shards" >&2; exit 1; }; \
	first=$$($(CURL) -X POST "$(BASE_URL)/reservations" -H "Idempotency-Key: smoke-1" -H "X-Request-ID: smoke-1" \
	  -d '$(BOOKING)') || { echo "run-all: POST /reservations failed" >&2; exit 1; }; \
	echo "$$first" | grep -q '"status":"confirmed"' || { echo "run-all: unexpected reservation: $$first" >&2; exit 1; }; \
	rid=$$(echo "$$first" | sed -n 's/.*"reservation_id":"\([^"]*\)".*/\1/p'); \
	again=$$(curl -fsi --max-time 5 -H "Content-Type: application/json" -X POST "$(BASE_URL)/reservations" \
	  -H "Idempotency-Key: smoke-1" -d '$(BOOKING)') || { echo "run-all: the retried POST /reservations failed" >&2; exit 1; }; \
	echo "$$again" | grep -qi '^Idempotent-Replayed: true' || { echo "run-all: the retry was not replayed" >&2; exit 1; }; \
	echo "$$again" | grep -q "\"reservation_id\":\"$$rid\"" || { echo "run-all: the retry got another reservation" >&2; exit 1; }; \
	$(CURL) "$(BASE_URL)/guests/smoke/reservations" | grep -q "\"reservation_id\":\"$$rid\"" \
	  || { echo "run-all: my bookings does not show $$rid" >&2; exit 1; }; \
	$(CURL) -X POST "$(BASE_URL)/reservations/$$rid/cancel" -d '{}' | grep -q '"status":"cancelled"' \
	  || { echo "run-all: cancelling $$rid failed" >&2; exit 1; }; \
	audit=$$($(CURL) "$(BASE_URL)/admin/audit") || { echo "run-all: GET /admin/audit failed" >&2; exit 1; }; \
	echo "$$audit" | grep -q '"over_allowance":0' && echo "$$audit" | grep -q '"drift":0' \
	  || { echo "run-all: the audit found a problem: $$audit" >&2; exit 1; }; \
	metrics=$$(curl -fs --max-time 5 "$(BASE_URL)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^hotel_reservations_total{result="confirmed"} 1$$' \
	  || { echo "run-all: /metrics does not count the confirmation" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^hotel_idempotent_replays_total 1$$' \
	  || { echo "run-all: /metrics does not count the replay" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) searched Lisbon (cache and 4 shards), booked $$rid, replayed the retry with the same Idempotency-Key, showed it in my bookings, cancelled it, passed the audit, and /metrics counted the confirmation and the replay"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=hotel --cov-report=term --cov-report=xml:coverage.xml
