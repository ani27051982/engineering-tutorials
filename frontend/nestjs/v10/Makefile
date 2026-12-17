# NestJS 10 tutorial. Use the Node.js major in .nvmrc (`nvm use`).

.PHONY: install build test test-unit test-integration test-regression test-e2e dev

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
