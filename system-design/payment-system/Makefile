# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus run,
# run-all and load-test.
# Each target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java
MAIN = com.tutorials.payments.PaymentApplication

.PHONY: test test-unit test-integration test-regression golden clean run run-all load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the deterministic scenarios in
# tests/regression/GoldenScenarios.java. Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic checkout simulation on a virtual clock (one PSP degrading, a hot
# merchant; numbers also in golden/load_test.json), (b) a streaming reconciliation of two
# million settlement lines, then (c) a short real HTTP run on a free port that checks
# correctness, not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.payments.loadtest.LoadTestMain

# Compile and start the payment service on 127.0.0.1:18021 (Ctrl-C to stop): the five
# examples, the checkout saga over two routed providers and a sharded ledger, GET /metrics.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN)

# The application's main serves until stopped, so run-all checks that it starts and answers.
SERVE_PREP = $(MVN) -q compile
SERVE_CMD = $(JAVA) -cp target/classes $(MAIN)
SERVE_URL = http://127.0.0.1:18021/ledger/accounts

# Smoke check behind run-all: start the server in the background, wait up to
# 20 s for SERVE_URL to answer 2xx on loopback, print OK, then stop it (the
# trap kills it however the recipe ends). It refuses to start if something
# already answers on that address, so it never checks the wrong server.
run-all:
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(SERVE_PREP) || exit 1; \
	$(SERVE_CMD) & pid=$$!; \
	i=0; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then echo "OK: the server answered $(SERVE_URL)"; exit 0; fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1
