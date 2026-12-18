# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus run,
# run-all and load-test. This folder is a self-contained Maven project (no parent POM).
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java
MAIN = com.tutorials.architectures.ArchitecturesApplication
EXAMPLES = com.tutorials.architectures.examples.Examples
PORT = 18121
MODE ?= monolith

.PHONY: test test-unit test-integration test-regression golden clean run run-all examples load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the deterministic scenarios in
# src/main/java/com/tutorials/architectures/examples/Examples.java and the load simulation.
# Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic simulation on a virtual clock (monolith, monolith with a bulkhead
# and microservices under a Black Friday spike, with and without a slow payment provider;
# numbers also in golden/load_test.json), then (b) a short real HTTP run on free ports that
# checks correctness (every checkout confirmed, stock sold = units bought, /metrics agrees),
# not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.architectures.sim.LoadTestMain

# Compile and start the shop on 127.0.0.1:18121 (Ctrl-C to stop). Both deployments run
# behind the same public API: ?mode=monolith (the default) or ?mode=microservices. The
# microservices' five internal services listen on free ports the OS picks (port 0).
# MODE=microservices makes that the default for requests without ?mode=.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT) --mode=$(MODE)

# The six worked examples, printed as JSON (the same output as the golden files).
examples:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(EXAMPLES)

SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
SERVE_URL = http://127.0.0.1:$(PORT)/health
BASE = http://127.0.0.1:$(PORT)

# run-all: run every worked example, then a real smoke check: start the server in the
# background, wait up to 20 s for SERVE_URL to answer, then in each mode list the products,
# add to a cart and check out (the monolith in one transaction, the microservices as a
# saga), read /metrics, then stop the server (the trap stops it however the recipe ends).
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
	echo "OK: the six worked examples ran"; \
	$(SERVE_CMD) > /dev/null & pid=$$!; \
	i=0; up=; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then up=1; break; fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	[ -n "$$up" ] || { echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1; }; \
	echo "OK: the server answered $(SERVE_URL)"; \
	for mode in monolith microservices; do \
	  curl -fs --max-time 5 "$(BASE)/products?limit=3&mode=$$mode" | grep -q '"sku":"sku-001"' \
	    || { echo "run-all: GET /products?mode=$$mode failed" >&2; exit 1; }; \
	  curl -fs --max-time 5 -X POST "$(BASE)/cart/smoke-$$mode/items?mode=$$mode" \
	    -H 'Content-Type: application/json' -d '{"sku":"sku-002","qty":2}' | grep -q '"qty":2' \
	    || { echo "run-all: POST /cart/smoke-$$mode/items failed" >&2; exit 1; }; \
	  curl -fs --max-time 10 -X POST "$(BASE)/checkout?mode=$$mode" -H 'Content-Type: application/json' \
	    -d "{\"userId\":\"smoke-$$mode\",\"checkoutId\":\"smoke-$$mode\"}" | grep -q '"outcome":"CONFIRMED"' \
	    || { echo "run-all: POST /checkout?mode=$$mode was not confirmed" >&2; exit 1; }; \
	  curl -fs --max-time 5 "$(BASE)/orders/ord-smoke-$$mode?mode=$$mode" | grep -q '"status":"CONFIRMED"' \
	    || { echo "run-all: GET /orders/ord-smoke-$$mode does not show the order" >&2; exit 1; }; \
	  echo "OK: $$mode: products, add to cart, checkout CONFIRMED, order stored"; \
	done; \
	curl -fs --max-time 2 "$(BASE)/metrics" | grep -q '^http_requests_total{service="shop",mode="microservices",route="/checkout",status="201"} 1' \
	  || { echo "run-all: /metrics does not count the checkout" >&2; exit 1; }; \
	curl -fs --max-time 2 "$(BASE)/metrics" | grep -q '^saga_checkouts_total{outcome="CONFIRMED"} 1' \
	  || { echo "run-all: /metrics does not count the saga" >&2; exit 1; }; \
	echo "OK: GET /metrics"
