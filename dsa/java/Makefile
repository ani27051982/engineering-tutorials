# Same four targets in every language folder (see CONTRIBUTING.md).
# Suites are selected with JUnit 5 tags. Run e.g. `make test MVN_FLAGS=-B` to see the
# per-class "Tests run" summary that -q hides.
MVN       ?= mvn
MVN_FLAGS ?= -q -B
JAVA      ?= java

.PHONY: test test-unit test-integration test-regression clean run run-all

test-unit:
	$(MVN) $(MVN_FLAGS) test -Dgroups=unit

test-integration:
	$(MVN) $(MVN_FLAGS) test -Dgroups=integration

test-regression:
	$(MVN) $(MVN_FLAGS) test -Dgroups=regression

# All three suites in one Maven run.
test:
	$(MVN) $(MVN_FLAGS) test -Dgroups=unit,integration,regression

clean:
	$(MVN) $(MVN_FLAGS) clean

# Every lesson class has a main that demonstrates it. Run one by its fully qualified name:
#   make run CLASS=datastructures.array.DynamicArray
run:
	@test -n "$(CLASS)" || { echo "usage: make run CLASS=<fully.qualified.Name>" >&2; exit 2; }
	$(MVN) $(MVN_FLAGS) compile
	$(JAVA) -cp target/classes $(CLASS)

# Compile once, then run every lesson main (each non-test .java file that declares
# `public static void main`), deriving the class name from its package and file name.
# Stops with a non-zero exit at the first demo that fails.
run-all:
	$(MVN) $(MVN_FLAGS) compile
	@set -e; \
	for f in $$(find . \( -path ./tests -o -path ./target \) -prune -o -name '*.java' -print \
	            | xargs grep -l 'public static void main' | sort); do \
		pkg=$$(sed -n 's/^package \(.*\);$$/\1/p' "$$f"); \
		cls="$$pkg.$$(basename "$$f" .java)"; \
		echo "==> $$cls"; \
		$(JAVA) -cp target/classes "$$cls"; \
	done
