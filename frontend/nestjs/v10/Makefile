# NestJS 10 tutorial. Use the Node.js major in .nvmrc (`nvm use`).

.PHONY: install build test test-unit test-integration test-regression test-e2e test-db db-demo dev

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

# The runnable TypeORM example (src/database/demo.ts); no DB = sql.js in memory.
db-demo:
	DB_TYPE=$(DB) npm run db:demo
