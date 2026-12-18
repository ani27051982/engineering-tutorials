# Model Context Protocol in TypeScript (ai/mcp/typescript): the same targets as every other folder.
# Author: Animesh Kumar Dubey
#
# Node 22 and `npm ci` first (`make install`). Tests use Node's built-in runner with the tsx loader,
# like dsa/nodejs. Suites are picked by TAG (the "[unit]" / "[integration]" / "[regression]" prefix
# of each top-level describe), not by folder: every target scans all of tests/, and a suite whose
# name does not match is skipped with its hooks, so no server or child process starts for it.
# Everything is offline: fake models, local ports (port 0), child processes of this node binary.
NODE ?= node
NPM ?= npm
TEST = $(NODE) --import tsx --test --test-concurrency=4 --test-name-pattern
TESTS = "tests/**/*.test.ts"
DEMOS = 01-first-server/demo.ts 02-client/demo.ts 03-transports/demo.ts \
        04-advanced-features/demo.ts 05-security/demo.ts 06-mcp-with-agent/demo.ts

.PHONY: install test test-unit test-integration test-regression golden typecheck run run-all clean

install:
	$(NPM) ci

test: test-unit test-integration test-regression

test-unit:
	$(TEST)='^\[unit\]' $(TESTS)

test-integration:
	$(TEST)='^\[integration\]' $(TESTS)

test-regression:
	$(TEST)='^\[regression\]' $(TESTS)

# Rewrites tests/regression/golden/*.json from current behaviour; review the diff before committing.
golden:
	GOLDEN_UPDATE=1 $(TEST)='^\[regression\]' $(TESTS)

typecheck:
	$(NODE) node_modules/typescript/bin/tsc -p .

# One lesson: make run LESSON=04-advanced-features
run:
	@test -n "$(LESSON)" || { echo 'usage: make run LESSON=<lesson folder>'; exit 2; }
	$(NODE) --import tsx $(LESSON)/demo.ts

run-all:
	@set -e; for f in $(DEMOS); do echo "==> $$f"; $(NODE) --import tsx "$$f"; done

clean:
	rm -rf node_modules
