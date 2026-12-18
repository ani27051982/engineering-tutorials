# DSA in Rust: the same four targets as every other language folder.
#
#   make test-unit          unit tests inside each module (#[cfg(test)] mod tests)
#   make test-integration   tests/integration/main.rs (several topics together)
#   make test-regression    tests/regression/main.rs (shared JSON fixtures + named bugs)
#   make test               all three
#
# Extras: make test-doc (runs the examples in the doc comments), make
# test-demos (runs every demo and compares its output with tests/demos/golden), make lint
# (clippy with warnings as errors), make fmt, make doc, make clean.
#
# Demos: every lesson folder has a demo.rs, registered in Cargo.toml as an
# [[example]] (Rust cannot put `fn main` in a library module).
#   make run EXAMPLE=array      cargo run --example array
#   make run-all                build every example once, then run each in turn

CARGO ?= cargo

.PHONY: test test-unit test-integration test-regression test-doc test-demos lint fmt doc clean run run-all

test: test-unit test-integration test-regression

test-unit:
	$(CARGO) test --lib

test-integration:
	$(CARGO) test --test integration

test-regression:
	$(CARGO) test --test regression

test-doc:
	$(CARGO) test --doc

test-demos:
	$(CARGO) test --test demos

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

# The example names, read from the [[example]] tables of Cargo.toml, so the
# list is never written twice.
EXAMPLES = $(shell awk '/^\[\[example\]\]/ { getline; if ($$1 == "name") { gsub(/"/, "", $$3); print $$3 } }' Cargo.toml)

run:
	@test -n "$(EXAMPLE)" || { echo "usage: make run EXAMPLE=<name>   (for example EXAMPLE=sorting_mergesort)"; exit 2; }
	$(CARGO) run --example $(EXAMPLE)

# Builds once, then runs every demo; stops at the first one that fails.
run-all:
	$(CARGO) build --examples
	@set -e; for name in $(EXAMPLES); do \
		echo "==> $$name"; \
		$(CARGO) run --quiet --example $$name; \
	done
