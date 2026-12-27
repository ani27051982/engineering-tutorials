# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus golden, run,
# run-all, examples and load-test. This folder is a self-contained Maven project (no parent POM).
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java
MAIN = com.tutorials.controlplane.ControlPlaneApplication
EXAMPLES = com.tutorials.controlplane.examples.Examples
PORT = 18157
RUN_DIR = target/run

.PHONY: test test-unit test-integration test-regression golden clean run run-all examples load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the worked examples and the simulated day.
# Review the diff before committing, and render the images again.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) one simulated day of 200 data servers for four designs (also in golden/day.json), then
# (b) the real system on free ports: the control plane and the object store are taken away, and
# every data server is restarted twice. It checks answers, not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.controlplane.sim.LoadTestMain

# Compile and start the whole system: customers use 127.0.0.1:18157. Addresses of the other doors
# and all logins are in target/run/env, readable by you only and worthless after the end (Ctrl-C),
# unless you set ADMIN_LOGIN_KEY and STOP_LIST_LOGIN_KEY: then they are good for eight hours.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT) $(RUN_DIR)

# The seven worked examples and the capacity plan as tables. Each one checks what the README says.
examples:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(EXAMPLES)

SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT) $(RUN_DIR) quiet
SERVE_URL = http://127.0.0.1:$(PORT)/health

# run-all: every worked example, then a smoke check of the real system: start it in the
# background, wait up to 20 s for SERVE_URL, see that a request without a key and an editor who
# publishes are refused, publish a change and wait until the customers see it, take the control
# plane and the object store away, restart every data server and see that all of them still serve
# the change; read /metrics, then stop (the trap stops the server however the recipe ends).
# It refuses to start if something already answers on that address, so it never checks the
# wrong server.
run-all:
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	fail() { echo "run-all: $$1" >&2; exit 1; }; \
	shop() { curl -s --max-time 10 -H "Authorization: Bearer $$ACME" "$$SHOP$$1"; }; \
	admin() { curl -s --max-time 10 -H "Authorization: Bearer $$1" -d "$$3" "$$ADMIN$$2"; }; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  fail "something already answers on $(SERVE_URL); stop it first"; \
	fi; \
	$(MVN) -q compile || exit 1; \
	$(JAVA) -cp target/classes $(EXAMPLES) > /dev/null || fail "the examples failed"; \
	echo "OK: the worked examples ran, and what the README says about them holds"; \
	$(SERVE_CMD) > /dev/null & pid=$$!; \
	i=0; up=; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)" && [ -s $(RUN_DIR)/env ]; then up=1; break; fi; \
	  kill -0 $$pid 2>/dev/null || fail "the server exited before answering $(SERVE_URL)"; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	[ -n "$$up" ] || fail "no answer from $(SERVE_URL) within 20 s"; \
	. ./$(RUN_DIR)/env; \
	curl -s --max-time 10 "$$SHOP/orders" | grep -q '"reason":"key"' || fail "a request without a key was not refused"; \
	shop /orders | grep -q '"customer":"acme"' || fail "acme was refused"; \
	shop /catalog/gift-cards | grep -q '"features":""' || fail "the gift cards are on too early"; \
	echo "OK: the server answered $(SERVE_URL), served acme and refused a request without a key"; \
	admin "$$EDITOR" /admin/drafts '' | grep -q '"draft":1' || fail "no draft"; \
	admin "$$EDITOR" /admin/drafts/1/changes '{"op":"set_switch","name":"gift-cards","on":true}' | grep -q true || fail "no change"; \
	admin "$$EDITOR" /admin/drafts/1/publish '' | grep -q '"reason":"role"' || fail "an editor could publish"; \
	admin "$$PUBLISHER" /admin/drafts/1/publish '{"everywhere":true}' | grep -q '"version":2' || fail "the publish failed"; \
	i=0; while [ $$i -lt 60 ] && [ "$$(curl -s "$(SERVE_URL)" | grep -o '"settings":2' | wc -l)" -ne 4 ]; do sleep 0.5; i=$$((i+1)); done; \
	shop /catalog/7 | grep -q '"features":"gift-cards"' || fail "the change has not arrived"; \
	echo "OK: a change went through the admin gateway, a file and all four data servers"; \
	curl -s "$$LAB/control-plane/stop" | grep -q done || fail "the control plane did not stop"; \
	curl -s "$$LAB/store/stop" | grep -q done || fail "the object store did not stop"; \
	curl -s --max-time 60 "$$LAB/servers/restart" | grep -q done || fail "the data servers did not restart"; \
	[ "$$(curl -s "$(SERVE_URL)" | grep -o '"settings":2,"from":"disk"' | wc -l)" -eq 4 ] || fail "not all servers started from their disks"; \
	for n in 1 2 3 4; do shop /catalog/7 | grep -q '"features":"gift-cards"' || fail "a server lost the change"; done; \
	echo "OK: with no control plane and no object store, all four servers restarted and serve the change"; \
	curl -fs --max-time 5 "http://127.0.0.1:$(PORT)/metrics" | grep -q '^gateway_settings_version{server="gateway-4",group="rest"} 2' \
	  || fail "/metrics does not show version 2"; \
	echo "OK: GET /metrics"
