# Design pattern tutorials (Java). Same four targets as every other language folder.
# Suites are selected with JUnit 5 tags; Maven compiles once and reuses the classes.
MVN ?= mvn
# Flags for the compile step of run / run-all (quiet by default).
MVN_FLAGS ?= -q

.PHONY: test test-unit test-integration test-regression clean run run-all

test-unit:
	$(MVN) -q test -Dgroups=unit

test-integration:
	$(MVN) -q test -Dgroups=integration

test-regression:
	$(MVN) -q test -Dgroups=regression

# All three suites in one Maven run (every test carries exactly one of the three tags).
test:
	$(MVN) -q test -Dgroups='unit | integration | regression'

clean:
	$(MVN) -q clean

# Run one lesson's main, for example: make run CLASS=creational.builder.HttpRequest
# The package is the folder path, so CLASS is <area>.<pattern>.<ClassName>.
run:
	@test -n "$(CLASS)" || { echo "usage: make run CLASS=<fully.qualified.ClassName>"; exit 2; }
	$(MVN) $(MVN_FLAGS) compile
	java -cp target/classes $(CLASS)

# Compile once, then run every lesson class that has a main (tests/ and target/ are skipped).
# The class name comes from the file's package line plus the file name; the first failure stops the loop.
run-all:
	$(MVN) $(MVN_FLAGS) compile
	@set -e; \
	for f in $$(grep -rl --include='*.java' 'public static void main' . | grep -v -e '^\./tests/' -e '^\./target/' | sort); do \
		pkg=$$(sed -n 's/^package \([A-Za-z0-9_.]*\);.*/\1/p' "$$f" | head -n 1); \
		cls="$${pkg:+$$pkg.}$$(basename "$$f" .java)"; \
		echo "==> $$cls"; \
		java -cp target/classes "$$cls"; \
	done
