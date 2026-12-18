# Database tutorials: the same four test targets as every other folder, plus helpers.
# Author: Animesh Kumar Dubey
#
#   make up / make down            start or stop every database (docker compose)
#   make test                      unit + integration + regression for the databases in DBS
#   make test DBS=postgresql,redis only those databases (what each CI workflow does)
#   make run LESSON=sql/ranking DB=oracle     print what a lesson's queries return
#   make check LESSON=sql/ranking             compare a lesson with expected.json on every database
#   make record LESSON=sql/ranking DB=postgresql   (re)write expected.json from one database
#   make seed                      regenerate sql/seed/*.sql from tools/make_seed.py
#   make golden                    rewrite the MongoDB/Redis golden outputs (review the diff)
#   make test-connect              the Java, Python and Node.js connection lessons in connect/
#   make coverage DB=mysql         unit + integration + regression with line coverage of that
#                                  database's Python code (coverage.xml; CI gates it at 90%)
PYTHON ?= python3
DBS ?= postgresql,mysql,oracle,sqlserver,mongodb,redis
export DBS
# Extra pytest arguments, e.g. COV="--cov=redis --cov-append --cov-report=" (what `make coverage` sets).
COV ?=
PYTEST = $(PYTHON) -m pytest $(COV)

.PHONY: test test-unit test-integration test-regression run check record seed golden up down test-connect coverage

test: test-unit test-integration test-regression

test-unit:
	$(PYTEST) -m unit

test-integration:
	$(PYTEST) -m integration

test-regression:
	$(PYTEST) -m regression

run:
	$(PYTHON) tools/sqlrun.py run $(LESSON) $(if $(DB),--db $(DB))

check:
	$(PYTHON) tools/sqlrun.py check $(LESSON) $(if $(DB),--db $(DB))

record:
	$(PYTHON) tools/sqlrun.py record $(LESSON) --db $(or $(DB),postgresql) $(if $(OVERRIDE),--override)

seed:
	$(PYTHON) tools/make_seed.py

golden:
	GOLDEN_UPDATE=1 $(PYTEST) -m regression

up:
	docker compose up -d --wait

down:
	docker compose down -v

# The connection lessons in connect/, all three languages, for the databases in DBS (a test for a
# database not in DBS is skipped). PYTHON is passed on so a virtualenv's python is used; the
# Node.js drivers are installed from package-lock.json the first time (npm ci), and Maven
# downloads the Java ones. Java has MongoDB and Redis lessons only, so for a SQL database it
# runs just its unit tests.
test-connect:
	$(MAKE) -C connect/python test PYTHON=$(PYTHON)
	@test -d connect/nodejs/node_modules || (cd connect/nodejs && npm ci --no-audit --no-fund)
	$(MAKE) -C connect/nodejs test
	$(MAKE) -C connect/java test

# The Python code one database workflow is responsible for: the SQL runner and seed generator
# (tools/) for a SQL database, the lesson scripts for MongoDB and Redis, and that database's
# connect/python lesson. Run the three suites with coverage, then write coverage.xml.
cov_paths = $(if $(filter mongodb redis,$(1)),--cov=$(1),--cov=tools) --cov=connect/python/$(1)

coverage:
	@case "$(DB)" in postgresql|mysql|oracle|sqlserver|mongodb|redis) ;; \
	  *) echo "usage: make coverage DB=postgresql|mysql|oracle|sqlserver|mongodb|redis" >&2; exit 2;; esac
	rm -f .coverage .coverage.* coverage.xml
	$(MAKE) test DBS=$(DB) COV="$(call cov_paths,$(DB)) --cov-append --cov-report="
	$(PYTHON) -m coverage xml -o coverage.xml
	$(PYTHON) -m coverage report
