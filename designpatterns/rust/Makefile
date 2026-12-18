# Same four targets as every other language folder (see CONTRIBUTING.md).
#   make test-unit         inline #[cfg(test)] modules inside each pattern
#   make test-integration  tests/integration/main.rs (several patterns together)
#   make test-regression   tests/regression/main.rs (shared JSON fixtures + named bugs)
#   make test              all three
# Extra: make lint (clippy + rustfmt check), make doc (doc tests + rustdoc),
#        make test-demos (runs every demo, compares with tests/demos/golden).
# Demos: make run EXAMPLE=creational_singleton   one lesson's demo.rs
#        make run-all                            every [[example]] in Cargo.toml

CARGO ?= cargo

.PHONY: test test-unit test-integration test-regression test-demos lint doc clean run run-all

# Every example name declared in Cargo.toml (one demo.rs per lesson).
EXAMPLES := $(shell awk '/^\[\[example\]\]/ {f = 1; next} f && /^name/ {gsub(/.*= *"|"/, ""); print; f = 0}' Cargo.toml)

test: test-unit test-integration test-regression

test-unit:
	$(CARGO) test --lib

test-integration:
	$(CARGO) test --test integration

test-regression:
	$(CARGO) test --test regression

test-demos:
	$(CARGO) test --test demos

lint:
	$(CARGO) fmt --check
	$(CARGO) clippy --all-targets -- -D warnings

doc:
	$(CARGO) test --doc
	$(CARGO) doc --no-deps

clean:
	$(CARGO) clean

run:
	@test -n "$(EXAMPLE)" || { echo "usage: make run EXAMPLE=<category>_<pattern>"; exit 2; }
	$(CARGO) run --quiet --example $(EXAMPLE)

# Build every example once, then run each; stop at the first failure.
run-all:
	$(CARGO) build --quiet --examples
	@set -e; for ex in $(EXAMPLES); do \
		echo "==> $$ex"; \
		$(CARGO) run --quiet --example $$ex; \
	done
