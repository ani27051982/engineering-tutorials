# Node.js connect lessons: the same four targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# Run `npm ci` once first (CI does the same). DBS (default: all six) picks the databases; a test
# for a database not in DBS is skipped, never failed.
#
#   make test DBS=postgresql,redis    unit + integration + regression for those databases
#   make run DB=oracle                one lesson's walkthrough (node oracle.js)
#   make run-all                      every lesson in DBS, stops at the first failure
#   make golden DBS=mysql             rewrite ../../tests/regression/golden/connect-nodejs-mysql.txt
#   make coverage DBS=mysql           the three suites once, with line coverage of mysql.js and books.js (lcov.info)
#
# The test globs are left to the shell (unquoted), so they work on Node 20 as well as 22.
# --test-concurrency=1: integration and regression files share one namespace per database, so
# they must not run at the same time.
NODE ?= node
DBS ?= postgresql,mysql,oracle,sqlserver,mongodb,redis
export DBS
comma := ,

.PHONY: test test-unit test-integration test-regression golden run run-all coverage

test: test-unit test-integration test-regression

test-unit:
	$(NODE) --test tests/unit/*.test.js

test-integration:
	$(NODE) --test --test-concurrency=1 tests/integration/*.test.js

test-regression:
	$(NODE) --test --test-concurrency=1 tests/regression/*.test.js

golden:
	GOLDEN_UPDATE=1 $(NODE) --test --test-concurrency=1 --test-name-pattern=unchanged tests/regression/*.test.js

run:
	@test -n "$(DB)" || { echo 'usage: make run DB=postgresql|mysql|oracle|sqlserver|mongodb|redis' >&2; exit 2; }
	$(NODE) $(DB).js

run-all:
	@set -e; for db in $(subst $(comma), ,$(DBS)); do echo "==> $$db"; $(NODE) $$db.js; done

# Line coverage of the lessons for the databases in DBS (and books.js, which they share): the three
# suites in one node --test run, written to lcov.info (CI gates it at 90%).
coverage:
	$(NODE) --test --test-concurrency=1 --experimental-test-coverage \
	  $(foreach db,$(subst $(comma), ,$(DBS)),--test-coverage-include=$(db).js) --test-coverage-include=books.js \
	  --test-reporter=spec --test-reporter-destination=stdout \
	  --test-reporter=lcov --test-reporter-destination=lcov.info \
	  tests/unit/*.test.js tests/integration/*.test.js tests/regression/*.test.js
