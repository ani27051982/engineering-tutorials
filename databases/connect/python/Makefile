# Python connect lessons: the same four targets as every other folder in the repo.
# Author: Animesh Kumar Dubey
#
# The tests live with the other database tests (databases/tests/*/test_connect_python*.py) so
# they share conftest.py; these targets run only them. DBS (default: all six) picks the databases;
# a lesson for a database not in DBS is skipped, never failed.
#
#   make test DBS=postgresql,redis       unit + integration + regression for those databases
#   make run DB=oracle                   print one lesson's walkthrough (python <db>/<db>.py)
#   make run-all                         every lesson in DBS, stops at the first failure
#   make golden DBS=mysql                rewrite tests/regression/golden/connect-python-mysql.txt
PYTHON ?= python3
DBS ?= postgresql,mysql,oracle,sqlserver,mongodb,redis
export DBS

DATABASES := $(abspath ../..)
comma := ,
PYTEST = cd $(DATABASES) && $(PYTHON) -m pytest -p no:cacheprovider
UNIT := tests/unit/test_connect_python.py
INTEGRATION := tests/integration/test_connect_python_integration.py
REGRESSION := tests/regression/test_connect_python_golden.py

.PHONY: test test-unit test-integration test-regression golden run run-all

test: test-unit test-integration test-regression

test-unit:
	$(PYTEST) -m unit $(UNIT)

test-integration:
	$(PYTEST) -m integration $(INTEGRATION)

test-regression:
	$(PYTEST) -m regression $(REGRESSION)

golden:
	cd $(DATABASES) && GOLDEN_UPDATE=1 $(PYTHON) -m pytest -p no:cacheprovider -m regression $(REGRESSION) -k unchanged

run:
	@test -n "$(DB)" || { echo 'usage: make run DB=postgresql|mysql|oracle|sqlserver|mongodb|redis' >&2; exit 2; }
	$(PYTHON) $(DB)/$(DB).py

run-all:
	@set -e; for db in $(subst $(comma), ,$(DBS)); do echo "==> $$db"; $(PYTHON) $$db/$$db.py; done
