# Author: Animesh Kumar Dubey
# Same four targets as every other folder in the repo (see CONTRIBUTING.md), plus run,
# run-all and load-test. This folder is a self-contained Maven project (no parent POM).
# Each test target runs one JUnit 5 tag. -B: batch mode; no transfer progress so the
# surefire "Tests run:" summary stays readable.
MVN ?= mvn -B --no-transfer-progress
JAVA ?= java
MAIN = com.tutorials.indexing.IndexingApplication
EXAMPLES = com.tutorials.indexing.examples.Examples
PORT = 18119

.PHONY: test test-unit test-integration test-regression golden clean run run-all examples load-test

test: test-unit test-integration test-regression

test-unit:
	$(MVN) test -Dgroups=unit

test-integration:
	$(MVN) test -Dgroups=integration

test-regression:
	$(MVN) test -Dgroups=regression

# Rewrites tests/regression/golden/*.json from the deterministic scenarios in
# src/main/java/com/tutorials/indexing/examples/Examples.java and the load simulation.
# Review the diff before committing.
golden:
	$(MVN) test -Dgroups=golden -Dgolden.excluded=none

clean:
	$(MVN) -q clean

# (a) the deterministic simulation on a virtual clock (B+ tree vs LSM under one mixed
# workload, 0 vs 3 vs 8 secondary indexes, local vs global index on 16 shards; numbers also
# in golden/load_test.json), then (b) a short real HTTP run on a free port with concurrent
# clients and an online index build, which checks correctness (read-your-writes through the
# indexes, every index matches the table afterwards, /metrics agrees), not speed.
load-test:
	$(MVN) -q compile
	$(JAVA) -cp target/classes com.tutorials.indexing.sim.LoadTestMain

# Compile and start the service (a 50,000-row orders table on a simulated disk with a
# buffer pool, plus a 16-shard copy with local and global indexes) on 127.0.0.1:18119.
run:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(MAIN) $(PORT)

# The five worked examples, printed as JSON (the same output as the golden files).
examples:
	$(MVN) -q compile
	$(JAVA) -cp target/classes $(EXAMPLES)

SERVE_CMD = $(JAVA) -cp target/classes $(MAIN) $(PORT)
SERVE_URL = http://127.0.0.1:$(PORT)/health
BASE = http://127.0.0.1:$(PORT)

# run-all: run every worked example, then a real smoke check: start the server in the
# background, wait up to 20 s for SERVE_URL to answer, insert an order and read it back
# with an index-only scan, build an index online and wait until it is ready, check that
# EXPLAIN now picks it, write to the sharded table and read it through the local and the
# global index, read /metrics, then stop the server (the trap stops it however the recipe
# ends). It refuses to start if something already answers on that address, so it never
# checks the wrong server.
run-all:
	@pid=; \
	trap 'if [ -n "$$pid" ]; then kill $$pid 2>/dev/null; wait $$pid 2>/dev/null; fi' EXIT; \
	if curl -s -o /dev/null --max-time 2 "$(SERVE_URL)"; then \
	  echo "run-all: something already answers on $(SERVE_URL); stop it first" >&2; exit 1; \
	fi; \
	$(MVN) -q compile || exit 1; \
	$(JAVA) -cp target/classes $(EXAMPLES) > /dev/null || { echo "run-all: the examples failed" >&2; exit 1; }; \
	echo "OK: the five worked examples ran"; \
	$(SERVE_CMD) > /dev/null & pid=$$!; \
	i=0; up=; while [ $$i -lt 40 ]; do \
	  if curl -fs -o /dev/null --max-time 2 "$(SERVE_URL)"; then up=1; break; fi; \
	  kill -0 $$pid 2>/dev/null || { echo "run-all: the server exited before answering $(SERVE_URL)" >&2; exit 1; }; \
	  sleep 0.5; i=$$((i+1)); \
	done; \
	[ -n "$$up" ] || { echo "run-all: no answer from $(SERVE_URL) within 20 s" >&2; exit 1; }; \
	echo "OK: the server answered $(SERVE_URL)"; \
	curl -fs --max-time 5 -X POST "$(BASE)/orders" -H 'Content-Type: application/json' \
	  -d '{"userId":987654,"status":"paid","amount":4200}' | grep -q '"userId":987654' \
	  || { echo "run-all: POST /orders failed" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/query?userId=987654&select=id,amount" | grep -q '"plan":"IndexOnlyScan"' \
	  || { echo "run-all: GET /query?userId=987654 did not use an index-only scan" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/query?userId=987654&select=id,amount" | grep -q '"amount":4200' \
	  || { echo "run-all: GET /query?userId=987654 did not return the new order" >&2; exit 1; }; \
	echo "OK: POST /orders then GET /query (index-only scan on orders_user_created)"; \
	curl -fs --max-time 5 -X POST "$(BASE)/indexes" -H 'Content-Type: application/json' \
	  -d '{"name":"orders_seller_status","columns":["sellerId","status"],"mode":"online"}' | grep -q '"state":"building"' \
	  || { echo "run-all: POST /indexes did not start an online build" >&2; exit 1; }; \
	i=0; while [ $$i -lt 80 ]; do \
	  if curl -fs --max-time 2 "$(BASE)/indexes/orders_seller_status" | grep -q '"state":"ready"'; then break; fi; \
	  sleep 0.25; i=$$((i+1)); \
	done; \
	[ $$i -lt 80 ] || { echo "run-all: the online index build did not finish within 20 s" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/explain?sellerId=42&status=shipped" | grep -q '"index":"orders_seller_status"' \
	  || { echo "run-all: EXPLAIN did not pick the new index" >&2; exit 1; }; \
	echo "OK: built orders_seller_status online and EXPLAIN picks it"; \
	curl -fs --max-time 5 -X POST "$(BASE)/sharded/orders" -H 'Content-Type: application/json' \
	  -d '{"userId":987654,"amount":99}' > /dev/null || { echo "run-all: POST /sharded/orders failed" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/sharded/orders?userId=987654&index=local" | grep -q '"shardsTouched":16' \
	  || { echo "run-all: the local index read did not scatter to 16 shards" >&2; exit 1; }; \
	curl -fs --max-time 5 "$(BASE)/sharded/orders?userId=987654&index=global-sync&covering=true" | grep -q '"shardsTouched":1,' \
	  || { echo "run-all: the global index read did not touch one shard" >&2; exit 1; }; \
	echo "OK: sharded read through the local index (16 shards) and the global index (1 shard)"; \
	curl -fs --max-time 2 "$(BASE)/metrics" | grep -q '^indexing_query_plans_total{plan="IndexOnlyScan"} 2' \
	  || { echo "run-all: /metrics does not count the two index-only scans" >&2; exit 1; }; \
	echo "OK: GET /metrics"
