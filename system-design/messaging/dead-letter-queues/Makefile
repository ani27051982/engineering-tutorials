# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md),
# plus load-test. Self-contained: nothing here depends on the folder depth.
#
# Author: Animesh Kumar Dubey
#
# The globs are quoted on purpose: Node 22's test runner expands them itself,
# so they behave the same on every shell.
NODE ?= node
PORT ?= 18129

.PHONY: test-unit test-integration test-regression test golden run run-all load-test coverage

test-unit:
	$(NODE) --test "tests/unit/*.test.js"

test-integration:
	$(NODE) --test "tests/integration/*.test.js"

test-regression:
	$(NODE) --test "tests/regression/*.test.js"

test:
	$(NODE) --test "tests/unit/*.test.js" "tests/integration/*.test.js" "tests/regression/*.test.js"

# Regenerate tests/regression/golden/*.json (only when a change is intended).
golden:
	$(NODE) scripts/generate-golden.js

# (a) deterministic simulation on a virtual clock (checked against its golden
# file), then (b) a short real HTTP run on 127.0.0.1, port 0.
load-test:
	$(NODE) scripts/load-test.js

# Start the pipeline (topic, processor, retry tiers, parking lot, DLQ,
# redrive, breakers, a fake fulfilment service) and the HTTP API in one
# process on port $(PORT) (same as `npm start`; Ctrl-C to stop).
run:
	PORT=$(PORT) $(NODE) src/index.js

# run-all prints every worked example, then checks the server that `make run` starts.
SERVE_PREP = $(NODE) scripts/run-scenarios.js
SERVE_CMD = PORT=$(PORT) $(NODE) src/index.js
SERVE_URL = http://127.0.0.1:$(PORT)/health
BASE_URL = http://127.0.0.1:$(PORT)
GOOD_BODY = {"orderId":"ord-smoke1","type":"OrderCreated","seq":1,"warehouse":"w-1","items":[{"sku":"sku-1","quantity":2}]}
POISON_BODY = {"orderId":"ord-smoke2","type":"OrderCreated","seq":1,"warehouse":"w-2","items":[{"sku":"sku-1","qty":2}]}

# Smoke check behind run-all: run the scenarios, start the server in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, POST
# one valid event and one poison event (qty instead of quantity), then wait
# up to 5 s until GET /orders/ord-smoke1 shows it applied, GET
# /dlq?key=ord-smoke2 shows the poison event dead-lettered as a SchemaError
# and GET /metrics shows dlq_depth 1; print OK, then stop the server (the
# trap kills it however the recipe ends). It refuses to start if something
# already answers on that address, so it never checks the wrong server.
run-all:
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) >/dev/null & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	    curl -fs -o /dev/null --max-time 5 -X POST -H 'content-type: application/json' -H 'x-request-id: run-all-good' --data '$(GOOD_BODY)' "$(BASE_URL)/orders" || { echo "run-all: POST $(BASE_URL)/orders (valid) did not answer 202" >&2; exit 1; }; \
	    curl -fs -o /dev/null --max-time 5 -X POST -H 'content-type: application/json' -H 'x-request-id: run-all-poison' --data '$(POISON_BODY)' "$(BASE_URL)/orders" || { echo "run-all: POST $(BASE_URL)/orders (poison) did not answer 202" >&2; exit 1; }; \
	    j=0; while [ $$j -lt 25 ]; do \
	      if curl -fs --max-time 5 "$(BASE_URL)/orders/ord-smoke1" | grep -q '"status":"CREATED"' \
	        && curl -fs --max-time 5 "$(BASE_URL)/dlq?key=ord-smoke2" | grep -q '"class":"SchemaError"' \
	        && curl -fs --max-time 5 "$(BASE_URL)/metrics" | grep -q '^dlq_depth 1$$'; then \
	        echo "OK: the server answered $(SERVE_URL), POST /orders twice, GET /orders/ord-smoke1 (applied), GET /dlq?key=ord-smoke2 (SchemaError) and GET /metrics (dlq_depth 1)"; exit 0; \
	      fi; \
	      sleep 0.2; j=$$((j+1)); \
	    done; \
	    echo "run-all: the valid event was not applied or the poison event did not reach the DLQ within 5 s" >&2; exit 1; \
	  fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1

# Line coverage of the lesson code over the same three suites; CI fails below 90%.
# c8 collects V8's own coverage from every test process (--all also counts files
# no test loads) and writes coverage/lcov.info plus a summary.
C8 ?= npx --yes c8@10.1.3
coverage:
	$(C8) --all --include 'src/**' --reporter=lcovonly --reporter=json-summary --reporter=text-summary --report-dir coverage $(NODE) --test "tests/unit/*.test.js" "tests/integration/*.test.js" "tests/regression/*.test.js"
