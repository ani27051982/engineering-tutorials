# Same targets as every other folder in the repo (see ../../../CONTRIBUTING.md),
# plus load-test. Self-contained: nothing here depends on the folder depth.
#
# Author: Animesh Kumar Dubey
#
# The globs are quoted on purpose: Node 22's test runner expands them itself,
# so they behave the same on every shell.
NODE ?= node
PORT ?= 18145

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

# (a) deterministic simulation on a virtual clock (normal day and flash sale,
# checked against its golden file), then (b) a short real HTTP run on
# 127.0.0.1, port 0.
load-test:
	$(NODE) scripts/load-test.js

# Start the checkout service (carts, inventory, saga, payments, orders) on
# port $(PORT) (same as `npm start`). Ctrl-C to stop.
run:
	PORT=$(PORT) $(NODE) src/index.js

# run-all prints every worked example, then checks the server that `make run` starts.
SERVE_PREP = $(NODE) scripts/run-scenarios.js
SERVE_CMD = PORT=$(PORT) $(NODE) src/index.js
SERVE_URL = http://127.0.0.1:$(PORT)/health
BASE_URL = http://127.0.0.1:$(PORT)
JSON = -H 'content-type: application/json' -H 'x-user-id: smoke'

# Smoke check behind run-all: run the scenarios, start the server in the
# background, wait up to 20 s for SERVE_URL to answer 2xx on loopback, then
# POST /cart/items, POST /checkout with an Idempotency-Key (201), pay it
# (200, an order id), send the same POST /checkout again (200, the same
# checkout: a replay), check GET /orders with X-Last-Order-Id lists the
# order, and GET /metrics shows 1 order in the funnel and 0 oversold units;
# print OK, then stop the server (the trap kills it however the recipe
# ends). It refuses to start if something already answers on that address,
# so it never checks the wrong server.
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
	    curl -fs -o /dev/null --max-time 5 -X POST $(JSON) --data '{"sku":"sku-mug","qty":2}' "$(BASE_URL)/cart/items" || { echo "run-all: POST /cart/items did not answer 200" >&2; exit 1; }; \
	    body='{"address":{"region":"NY","zip":"10001"},"promoCodes":["SAVE10"]}'; \
	    code=$$(curl -s -o /tmp/run-all-18145-start.json -w '%{http_code}' --max-time 5 -X POST $(JSON) -H 'idempotency-key: run-all-key-0001' --data "$$body" "$(BASE_URL)/checkout"); \
	    [ "$$code" = 201 ] || { echo "run-all: POST /checkout answered $$code, not 201" >&2; exit 1; }; \
	    cid=$$(sed -n 's/.*"checkoutId":"\([A-Za-z0-9_.-]*\)".*/\1/p' /tmp/run-all-18145-start.json); \
	    [ -n "$$cid" ] || { echo "run-all: POST /checkout returned no checkoutId" >&2; exit 1; }; \
	    oid=$$(curl -fs --max-time 10 -X POST $(JSON) --data '{"card":"ok"}' "$(BASE_URL)/checkout/$$cid/pay" | sed -n 's/.*"orderId":"\([A-Za-z0-9_-]*\)".*/\1/p'); \
	    [ -n "$$oid" ] || { echo "run-all: POST /checkout/$$cid/pay returned no orderId" >&2; exit 1; }; \
	    again=$$(curl -fs --max-time 5 -X POST $(JSON) -H 'idempotency-key: run-all-key-0001' --data "$$body" "$(BASE_URL)/checkout" | sed -n 's/.*"checkoutId":"\([A-Za-z0-9_.-]*\)".*/\1/p'); \
	    [ "$$again" = "$$cid" ] || { echo "run-all: the resent POST /checkout did not replay $$cid" >&2; exit 1; }; \
	    curl -fs --max-time 5 -H 'x-user-id: smoke' -H "x-last-order-id: $$oid" "$(BASE_URL)/orders" | grep -q "\"$$oid\"" || { echo "run-all: GET /orders does not list $$oid" >&2; exit 1; }; \
	    metrics=$$(curl -fs --max-time 5 "$(BASE_URL)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	    printf '%s\n' "$$metrics" | grep -q '^checkout_funnel_total{stage="ordered"} 1$$' || { echo "run-all: GET /metrics does not show 1 order in the funnel" >&2; exit 1; }; \
	    printf '%s\n' "$$metrics" | grep -q '^inventory_oversold_units 0$$' || { echo "run-all: GET /metrics does not show 0 oversold units" >&2; exit 1; }; \
	    rm -f /tmp/run-all-18145-start.json; \
	    echo "OK: the server answered $(SERVE_URL), POST /cart/items, POST /checkout (201, $$cid), POST /checkout/$$cid/pay (order $$oid), the same POST /checkout again (replayed $$cid), GET /orders (lists $$oid) and GET /metrics (1 order in the funnel, 0 oversold)"; exit 0; \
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
