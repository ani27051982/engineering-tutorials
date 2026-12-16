# Same four targets as every other language folder (see CONTRIBUTING.md).
#   make test-unit         inline #[cfg(test)] modules inside each pattern
#   make test-integration  tests/integration/main.rs (several patterns together)
#   make test-regression   tests/regression/main.rs (shared JSON fixtures + named bugs)
#   make test              all three
# Extra: make lint (clippy + rustfmt check), make doc (doc tests + rustdoc).

CARGO ?= cargo

.PHONY: test test-unit test-integration test-regression lint doc clean

test: test-unit test-integration test-regression

test-unit:
	$(CARGO) test --lib

test-integration:
	$(CARGO) test --test integration

test-regression:
	$(CARGO) test --test regression

lint:
	$(CARGO) fmt --check
	$(CARGO) clippy --all-targets -- -D warnings

doc:
	$(CARGO) test --doc
	$(CARGO) doc --no-deps

clean:
	$(CARGO) clean
