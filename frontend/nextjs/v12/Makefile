# Next.js 12 tutorial. Use the Node.js major in .nvmrc (`nvm use`).
APP := nextjs/v12

export NEXT_TELEMETRY_DISABLED := 1

.PHONY: install build test test-unit test-integration test-regression test-e2e dev

install:
	npm ci

build:
	npm run build

test-unit:
	npm run test:unit

test-integration:
	npm run test:integration

test-regression:
	npm run test:regression

test: test-unit test-integration test-regression

# Shared Playwright journeys in frontend/e2e (needs Node.js 20+ and Chromium).
test-e2e:
	$(MAKE) build
	$(MAKE) -C ../../e2e test APP=$(APP)

dev:
	npm run dev
