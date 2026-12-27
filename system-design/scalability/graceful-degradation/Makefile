# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus golden,
# run, run-all and load-test.
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java -Dsun.net.httpserver.nodelay=true
MAIN = com.tutorials.degradation.GracefulDegradationApplication
PORT = 18139

.PHONY: test test-unit test-integration test-regression golden clean run run-all load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the worked examples in
# src/main/java/com/tutorials/degradation/examples/Scenarios.java. Review the diff before
# committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic chaos load test on a virtual clock (1,200 page views/s across three
# regions for 60 s, a fixed fault schedule, five configurations; numbers also in
# golden/load_test.json), then (b) a short real HTTP run on a free port that injects faults
# through the API and checks correctness, not speed. HTTP_RUNS=10 repeats (b).
HTTP_RUNS ?= 1
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.degradation.loadtest.LoadTestMain $(HTTP_RUNS)

# Compile and start the product page service on 127.0.0.1:18139 (Ctrl-C to stop):
# GET /products/{sku}, POST /faults, POST /brownout, GET /metrics and the rest of the API in
# the README.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

SERVE_PREP = $(MVN) -q compile
SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
BASE = http://127.0.0.1:$(PORT)
SERVE_URL = $(BASE)/health

# run-all: print every worked example (the same output as the golden files), then a smoke
# check of the server: start it in the background, wait up to 20 s for SERVE_URL to answer
# on loopback, render a product page, hang recommendations and render it again (it must come
# back degraded, not failed), buy it at the price shown, read the metrics, then stop it (the
# trap stops it however the recipe ends). It refuses to start if something already answers
# on that address, so it never checks the wrong server.
run-all:
	@$(SERVE_PREP) || exit 1; \
	$(JAVA) -cp target/classes com.tutorials.degradation.examples.Scenarios || exit 1; \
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
	curl -fs --max-time 5 "$(BASE)/products/sku-1?region=eu" | grep -Eq '"status":"(FULL|DEGRADED)"' \
	  || { echo "run-all: GET /products/sku-1 did not render" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/products/sku-1?region=eu rendered"; \
	curl -fs --max-time 5 -X POST "$(BASE)/faults" -H 'Content-Type: application/json' \
	  -d '{"dependency":"recommendations","region":"eu","mode":"hang","seconds":30}' > /dev/null \
	  || { echo "run-all: POST /faults failed" >&2; exit 1; }; \
	curl -fs --max-time 5 -D - -o /dev/null "$(BASE)/products/sku-1?region=eu" | grep -qi '^X-Degraded:.*recommendations=static' \
	  || { echo "run-all: with recommendations hung the page was not served degraded" >&2; exit 1; }; \
	echo "OK: recommendations hung; page served with X-Degraded: recommendations=static"; \
	price=; i=0; while [ -z "$$price" ] && [ $$i -lt 20 ]; do \
	  price=$$(curl -fs --max-time 5 "$(BASE)/products/sku-1?region=eu" | grep -o '"amountMinor":[0-9]*' | head -1 | cut -d: -f2); \
	  i=$$((i+1)); \
	done; \
	[ -n "$$price" ] || { echo "run-all: no price on the page" >&2; exit 1; }; \
	curl -fs --max-time 5 -X POST "$(BASE)/checkout" -H 'Content-Type: application/json' \
	  -d "{\"region\":\"eu\",\"sku\":\"sku-1\",\"qty\":1,\"shownPriceMinor\":$$price}" | grep -q '"result":"CHARGED"' \
	  || { echo "run-all: POST /checkout did not charge" >&2; exit 1; }; \
	echo "OK: POST $(BASE)/checkout charged $$price at the price shown"; \
	curl -fs --max-time 5 "$(BASE)/metrics" | grep -Eq '^page_requests_total\{.*status="degraded".*\} [1-9]' \
	  || { echo "run-all: GET /metrics does not count the degraded page" >&2; exit 1; }; \
	echo "OK: GET $(BASE)/metrics counts degraded pages"
