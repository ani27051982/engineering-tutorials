# NestJS 11 tutorial. Use the Node.js major in .nvmrc (`nvm use`).

.PHONY: install build test test-unit test-integration test-regression test-coverage test-e2e test-db test-db-coverage db-demo dev

install:
	npm ci

# `nest build` compiles with SWC (nest-cli.json) and type-checks with tsc.
build:
	npm run build

test-unit:
	npm run test:unit

test-integration:
	npm run test:integration

test-regression:
	npm run test:regression

test: test-unit test-integration test-regression

# Unit, integration, regression and API e2e suites in one run with line
# coverage of src/ (coverage/lcov.info); CI fails below 90%.
test-coverage:
	npm run test:coverage

# supertest against the whole app over HTTP (no browser needed).
test-e2e:
	npm run test:e2e

dev:
	npm start

# Real databases (see "Databases" in README.md). DB is postgres, mysql, oracle
# or mssql (postgresql and sqlserver, the docker-compose names, work too).
# Start one first: docker compose -f ../../../databases/docker-compose.yml up -d --wait postgresql
DB ?=

# The database e2e suite against DB. Without DB it would only skip.
test-db:
	@test -n "$(DB)" || (echo "set DB, e.g. make test-db DB=postgres" && exit 1)
	DB_TYPE=$(DB) npm run test:db

# CI's coverage on a real database: the default suites (sql.js) and the database
# e2e suite (DB=...) each write Istanbul JSON; nyc merges the two runs into one
# report (coverage/lcov.info), so a line counts if either run executed it.
NYC ?= npx --yes nyc@17.1.0
test-db-coverage:
	@test -n "$(DB)" || (echo "set DB, e.g. make test-db-coverage DB=postgres" && exit 1)
	rm -rf coverage
	npx jest tests/unit tests/integration tests/regression tests/e2e --maxWorkers=2 --testTimeout=30000 --coverage --coverageReporters=json --coverageDirectory=coverage/suites
	DB_TYPE=$(DB) npx jest tests/database --runInBand --testTimeout=60000 --coverage --coverageReporters=json --coverageDirectory=coverage/database
	mkdir -p coverage/parts
	cp coverage/suites/coverage-final.json coverage/parts/suites.json
	cp coverage/database/coverage-final.json coverage/parts/database.json
	$(NYC) merge coverage/parts coverage/merged/coverage.json
	$(NYC) report --temp-dir coverage/merged --report-dir coverage --reporter=lcovonly --reporter=text-summary

# The runnable TypeORM example (src/database/demo.ts); no DB = sql.js in memory.
db-demo:
	DB_TYPE=$(DB) npm run db:demo
