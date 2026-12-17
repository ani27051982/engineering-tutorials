# Shared Playwright suite. Needs Node.js 20 or newer and a built app.
#   make test APP=react/v19      run every journey against one app
#   make install                 install Playwright and Chromium
APP ?=

.PHONY: install test

node_modules: package-lock.json
	npm ci
	@touch node_modules

install: node_modules
	npx playwright install --with-deps chromium

test: node_modules
	@test -n "$(APP)" || (echo "set APP, e.g. make test APP=angular/v17" && exit 1)
	APP=$(APP) npx playwright test
