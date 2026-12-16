# Same four targets as every other language folder (see ../../CONTRIBUTING.md).
#
# The globs are quoted on purpose: Node 22's test runner expands them itself,
# so they behave the same on every shell. Passing a bare directory such as
# `tests/unit/` does NOT work on Node 22 (it tries to run the directory as a file).
NODE ?= node

.PHONY: test-unit test-integration test-regression test

test-unit:
	$(NODE) --test "tests/unit/*.test.js"

test-integration:
	$(NODE) --test "tests/integration/*.test.js"

test-regression:
	$(NODE) --test "tests/regression/*.test.js"

test:
	$(NODE) --test "tests/unit/*.test.js" "tests/integration/*.test.js" "tests/regression/*.test.js"
