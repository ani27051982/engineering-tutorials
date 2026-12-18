# Same four targets as every other language folder (see ../../CONTRIBUTING.md).
#
# The globs are quoted on purpose: Node 22's test runner expands them itself,
# so they behave the same on every shell. `**` matches any depth (including
# none), so a new test file is picked up wherever it sits under tests/<suite>/
# and this Makefile never needs editing. Passing a bare directory such as
# `tests/unit/` does NOT work on Node 22 (it tries to run the directory as a file).
NODE ?= node

# Every lesson file that ends with the runnable-demo guard
# `if (process.argv[1] === import.meta.filename) main();` (one per lesson folder).
DEMOS = $(shell grep -rl --include='*.js' 'process.argv\[1\] === import.meta.filename' datastructures algorithms | sort)

.PHONY: test-unit test-integration test-regression test run run-all coverage

test-unit:
	$(NODE) --test "tests/unit/**/*.test.js"

test-integration:
	$(NODE) --test "tests/integration/**/*.test.js"

test-regression:
	$(NODE) --test "tests/regression/**/*.test.js"

test:
	$(NODE) --test "tests/unit/**/*.test.js" "tests/integration/**/*.test.js" "tests/regression/**/*.test.js"

# Run one lesson's demo: make run FILE=datastructures/array/dynamic-array.js
# (the same as `node <file>`).
run:
	@test -n "$(FILE)" || { echo 'usage: make run FILE=<path/to/lesson.js>'; exit 2; }
	$(NODE) $(FILE)

# Run every lesson's demo in turn; stops with a non-zero exit at the first failure.
run-all:
	@set -e; for f in $(DEMOS); do echo "==> $$f"; $(NODE) "$$f"; done

# Line coverage of the lesson code over the same three suites; CI fails below 90%.
# c8 collects V8's own coverage from every test process (--all also counts files
# no test loads) and writes coverage/lcov.info plus a summary.
C8 ?= npx --yes c8@10.1.3
coverage:
	$(C8) --all --include 'datastructures/**' --include 'algorithms/**' --include 'index.js' --reporter=lcovonly --reporter=json-summary --reporter=text-summary --report-dir coverage $(NODE) --test "tests/unit/**/*.test.js" "tests/integration/**/*.test.js" "tests/regression/**/*.test.js"
