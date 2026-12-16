# Same four targets as every other language folder (see CONTRIBUTING.md).
#
# Node 22's test runner does not accept a bare directory such as
# `tests/unit/`, so each target passes a quoted glob that node expands itself.
NODE ?= node

.PHONY: test test-unit test-integration test-regression

test-unit:
	$(NODE) --test "tests/unit/*.test.js"

test-integration:
	$(NODE) --test "tests/integration/*.test.js"

test-regression:
	$(NODE) --test "tests/regression/*.test.js"

test: test-unit test-integration test-regression
