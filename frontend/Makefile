# Run the frontend projects from here. Each project builds and tests with the
# Node.js major in its .nvmrc; with nvm installed this Makefile switches for you.
#   make test                    unit + integration + regression in every project
#   make test FRAMEWORK=react    only react/v*
#   make test-e2e APP=angular/v17  browser journeys for one app (Node 20+, Chromium)
#   make fixtures                regenerate fixtures and demo data, then re-sync shared code
#   make check                   fail if any generated or synced file is stale (CI)

FRAMEWORKS := angular react nextjs nestjs
FRAMEWORK ?=
PROJECTS := $(sort $(dir $(wildcard $(foreach f,$(if $(FRAMEWORK),$(FRAMEWORK),$(FRAMEWORKS)),$(f)/v*/Makefile))))

# Use nvm when it is installed, so each project gets its own Node version.
NVM := $(if $(wildcard $(NVM_DIR)/nvm.sh),. $(NVM_DIR)/nvm.sh && nvm install >/dev/null && nvm use >/dev/null &&,)

.PHONY: install test test-unit test-integration test-regression build test-e2e fixtures sync check list

install test test-unit test-integration test-regression build:
	@set -e; for p in $(PROJECTS); do echo "==> $$p: make $@"; \
	  (cd $$p && bash -c '$(NVM) $(MAKE) --no-print-directory $@'); done

test-e2e:
	@test -n "$(APP)" || (echo "set APP, e.g. make test-e2e APP=react/v19" && exit 1)
	$(MAKE) -C $(APP) test-e2e

fixtures:
	python3 tools/generate_fixtures.py
	python3 tools/sync_shared.py

sync:
	python3 tools/sync_shared.py

check:
	python3 tools/generate_fixtures.py >/dev/null
	python3 tools/sync_shared.py --check
	git diff --exit-code -- fixtures '*/v*/public/api' '*/v*/data'

list:
	@for p in $(PROJECTS); do echo $$p; done
