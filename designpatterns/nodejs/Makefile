# Same four targets as every other language folder (see CONTRIBUTING.md),
# plus `run-all` for the lesson demos.
#
# Node 22's test runner does not accept a bare directory such as
# `tests/unit/`, so each target passes a quoted glob that node expands itself.
NODE ?= node

# Every lesson file that ends with the `main()` guard
# (`if (process.argv[1] === import.meta.filename) main();`).
LESSON_MAINS = $(shell grep -rlF --include='*.js' 'process.argv[1] === import.meta.filename' creational structural behavioral microservices | sort)

.PHONY: test test-unit test-integration test-regression run-all

test-unit:
	$(NODE) --test "tests/unit/*.test.js"

test-integration:
	$(NODE) --test "tests/integration/*.test.js"

test-regression:
	$(NODE) --test "tests/regression/*.test.js"

test: test-unit test-integration test-regression

# Runs every lesson demo in turn and stops at the first one that fails.
run-all:
	@set -e; for f in $(LESSON_MAINS); do echo "==> $$f"; $(NODE) $$f; done
