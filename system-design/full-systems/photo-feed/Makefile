# Same targets as every other folder in the repo (see CONTRIBUTING.md), plus load-test.
# Self-contained: run every target from this folder (system-design/full-systems/photo-feed).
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

# Start the photo service (users, follows, pre-signed uploads, posts, feed,
# likes, comments, stories, media through the CDN, /metrics) on
# 127.0.0.1:18146 with its background workers (Ctrl-C to stop).
run:
	$(PYTHON) -m photofeed.http_api

# (a) deterministic virtual-clock load test (evening peak plus a celebrity
# post, four fan-out and counter strategies; also in golden/load_simulation.json),
# (b) a short real HTTP run on a free port that checks feed correctness
# (every post seen once by every eligible follower, never by a blocked user)
# and the counts.
load-test:
	$(PYTHON) -m photofeed.loadtest

# Run the six worked examples and the capacity plan (they finish on their
# own), then a real smoke check of the server from `make run`: start it in the
# background, wait up to 20 s for /health, then photofeed.smoke creates three
# users, uploads a photo to a pre-signed URL (a tampered URL must get 403),
# posts it and retries the post (same id), waits for processing, requires the
# follower's feed to hold it once and the blocked user to see it nowhere,
# fetches the media through the CDN (MISS then HIT), likes it and checks
# /metrics; curl then requires /health and the Prometheus counters. The trap
# stops the server however the recipe ends. It refuses to start if something
# already answers on the port, so it never checks the wrong server.
SERVE_CMD = $(PYTHON) -m photofeed.http_api
BASE_URL = http://127.0.0.1:18146

run-all:
	$(PYTHON) -m photofeed.demo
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
	echo "smoke check against $(BASE_URL):"; \
	$(PYTHON) -m photofeed.smoke "$(BASE_URL)" || exit 1; \
	curl -fs --max-time 5 "$(BASE_URL)/health" | grep -q '"status":"ok"' \
	  || { echo "run-all: GET /health did not answer ok" >&2; exit 1; }; \
	metrics=$$(curl -fs --max-time 5 "$(BASE_URL)/metrics") || { echo "run-all: GET /metrics failed" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^http_requests_total{method="POST",route="/posts",status="202"} 1$$' \
	  || { echo "run-all: /metrics does not count exactly one 202 from POST /posts" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^cdn_requests_total{result="HIT"} 1$$' \
	  || { echo "run-all: /metrics does not count the CDN hit" >&2; exit 1; }; \
	echo "$$metrics" | grep -q '^queue_depth{queue="media"} 0$$' \
	  || { echo "run-all: the media queue is not empty" >&2; exit 1; }; \
	echo "OK: $(BASE_URL) took a pre-signed upload, processed the post, delivered it once to the follower and never to the blocked user, served it through the CDN and counted it all on /metrics"

# Line coverage of the lesson code (not the tests), every suite in one run.
# Writes coverage.xml (Cobertura); CI fails the build below 90% and publishes the badge.
coverage:
	$(PYTEST) --cov=photofeed --cov-report=term --cov-report=xml:coverage.xml
