# DSA in Rust: the same four targets as every other language folder.
#
#   make test-unit          unit tests inside each module (#[cfg(test)] mod tests)
#   make test-integration   tests/integration/main.rs (several topics together)
#   make test-regression    tests/regression/main.rs (shared JSON fixtures + named bugs)
#   make test               all three
#
# Extras: make test-doc (runs the examples in the doc comments), make lint
# (clippy with warnings as errors), make fmt, make doc, make clean.

CARGO ?= cargo

.PHONY: test test-unit test-integration test-regression test-doc lint fmt doc clean

test: test-unit test-integration test-regression

test-unit:
	$(CARGO) test --lib

test-integration:
	$(CARGO) test --test integration

test-regression:
	$(CARGO) test --test regression

test-doc:
	$(CARGO) test --doc

lint:
	$(CARGO) clippy --all-targets -- -D warnings

# cargo fmt only follows `mod` declarations, and the test files are declared
# by build.rs at compile time, so format them explicitly too.
fmt:
	$(CARGO) fmt
	rustfmt --edition 2021 build.rs tests/integration/*.rs tests/regression/*.rs

doc:
	$(CARGO) doc --no-deps

clean:
	$(CARGO) clean
